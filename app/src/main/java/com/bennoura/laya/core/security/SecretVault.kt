package com.bennoura.laya.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.bennoura.laya.core.storage.LayaSettings
import com.bennoura.laya.core.storage.LayaSettingsStore
import com.bennoura.laya.core.storage.StorageGuard
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ExecutionMode { CLOUD_AUTO, LOCAL_ONLY }
enum class LocalBackendChoice { AUTO, NPU, GPU, CPU }
enum class AppThemeMode { SYSTEM, LIGHT, DARK }

data class LocalLlmConfig(
    val backend: LocalBackendChoice = LocalBackendChoice.GPU,
    val maxNumTokens: Int = 2048,
    val maxPromptChars: Int = 4096,
    val temperature: Float = 0.2f,
    val topK: Int = 40,
    val topP: Float = 0.95f,
    val autoUnloadSec: Int = 60
)

/** Résultat d'une passe d'import/migration : ce qui a été chiffré et ce qui a été effacé. */
data class SecretImportReport(
    val importedKeys: List<String> = emptyList(),
    val importedSettings: List<String> = emptyList(),
    val wipedFiles: List<String> = emptyList(),
    val alreadyPresentSkipped: List<String> = emptyList()
)

/**
 * ÉTAPE 1 — Coffre de secrets. Règles désormais appliquées :
 *
 * 1. LE COFFRE CHIFFRÉ EST L'UNIQUE SOURCE À L'EXÉCUTION.
 *    Tous les getters de clés lisent uniquement `putSecret`/`getSecret`
 *    (AndroidKeystore, AES-256-GCM). Aucun getter ne lit plus un fichier
 *    en clair (`Download/LayaOmni/Keys/`, `config_laya.txt`).
 * 2. ZÉRO EXPORT EN CLAIR. `syncToConfigTxt()` n'écrit plus jamais de
 *    secret dans un fichier : il importe ce qui traîne en clair, puis
 *    persiste uniquement les paramètres NON secrets
 *    (`System/laya_settings.json`, via [LayaSettingsStore]).
 * 3. IMPORT PUIS EFFACEMENT. Une clé déposée en clair dans `Keys/` ou
 *    dans l'ancien `config_laya.txt` est chiffrée dans le coffre, puis le
 *    fichier en clair est effacé de façon sécurisée
 *    ([StorageGuard.secureWipe]). Après migration, le fichier n'existe plus.
 * 4. PARAMÈTRES NON SECRETS EXTERNALISÉS (Étape 2). URL, chemins, modèles,
 *    ordre des moteurs d'image, hyperparamètres LLM : ils vivent dans
 *    `LayaSettings` / `assets/laya/config/defaults.json`, jamais en dur ici.
 *    Les anciennes constantes `DEFAULT_*` ont été supprimées.
 *
 * Compatibilité : toutes les méthodes publiques existantes sont conservées
 * (mêmes noms, mêmes signatures). `loadFromConfigTxtIfPresent()` et
 * `syncToConfigTxt()` restent appelables mais ne font plus ce que leur nom
 * suggérait : elles déclenchent l'import sécurisé + la persistance des
 * paramètres non secrets.
 */
class SecretVault(context: Context, private val storageGuard: StorageGuard) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("laya_vault_enc", Context.MODE_PRIVATE)
    private val alias = "LayaMasterKey_AES256"
    private val settingsStore = LayaSettingsStore(appContext, storageGuard)
    private val importLock = Any()

    init {
        // CORRECTIF DÉMARRAGE : l'initialisation du coffre ne doit JAMAIS
        // faire crasher le lancement. Chaque étape est isolée : si le
        // Keystore, les paramètres ou l'import d'une clé en clair échoue,
        // l'application démarre quand même en mode dégradé (coffre vide,
        // paramètres par défaut) au lieu de mourir dans AppContainer().
        runCatching { settingsStore.ensureSeeded() }
        runCatching { importLegacySecretsIfPresent() }
    }

    /** Accès en lecture seule aux paramètres anti-SSRF de l'Étape 3. */
    fun getAllowedSkillHosts(): List<String> =
        runCatching { settingsStore.load().allowedSkillHosts }.getOrDefault(emptyList())
    fun isHttpAllowedForSkills(): Boolean =
        runCatching { settingsStore.load().allowHttpForSkills }.getOrDefault(false)
    fun isPrivateNetworkAllowedForSkills(): Boolean =
        runCatching { settingsStore.load().allowPrivateNetworkForSkills }.getOrDefault(false)

    /** Correspondance SoC -> dossier de binaires NPU (Étape 5, externalisée). */
    fun getNpuSocFolders(): Map<String, String> =
        runCatching { settingsStore.load().npuSocFolders }.getOrDefault(emptyMap())

    // ------------------------------------------------------------------
    // Coffre chiffré (AndroidKeystore, AES-GCM) — seule source à l'exécution
    // ------------------------------------------------------------------

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    fun putSecret(key: String, value: String) {
        if (value.isBlank()) { runCatching { prefs.edit().remove(key).apply() }; return }
        runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, getOrCreateKey()) }
            val payload = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            prefs.edit().putString(key, payload).apply()
        }
    }

    fun getSecret(key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        val parts = raw.split(":", limit = 2)
        if (parts.size != 2) return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            }
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrNull()
    }

    fun hasSecret(key: String): Boolean = getSecret(key)?.isNotBlank() == true

    fun deleteSecret(key: String) {
        runCatching { prefs.edit().remove(key).apply() }
    }

    // ------------------------------------------------------------------
    // Import sécurisé : Keys/ puis config_laya.txt, puis effacement
    // ------------------------------------------------------------------

    /** Fichier de clé en clair -> clé du coffre. `multi` = plusieurs tokens par fichier. */
    private val keyImportMap: List<Triple<String, String, Boolean>> = listOf(
        Triple("Agnes.txt", "agnes_key", false),
        Triple("groq.txt", "groq_key", false),
        Triple("openrouter.txt", "openrouter_key", false),
        Triple("here.txt", "here_api_key", false),
        Triple("hf.txt", "hf_tokens", true),
        Triple("horde.txt", "horde_key", false),
        Triple("pollinations.txt", "pollinations_key", false),
        Triple("cf.txt", "cf_api_token", false),
        Triple("fal.txt", "fal_key", false),
        Triple("segmind.txt", "segmind_key", false)
    )

    private fun readKeyLinesFromDir(dir: File, fileName: String): List<String> = runCatching {
        val exact = File(dir, fileName)
        val target = if (exact.exists() && exact.canRead()) exact
        else dir.listFiles()?.firstOrNull { it.isFile && it.name.equals(fileName, ignoreCase = true) }
        if (target == null || !target.exists() || !target.canRead()) return emptyList()
        target.readLines(Charsets.UTF_8)
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
    }.getOrDefault(emptyList())

    /**
     * Import des clés depuis un dossier `Keys/`.
     *
     * - `wipe = true` (par défaut) : les fichiers en clair sont effacés
     *   après import — c'est le cas des fichiers déposés temporairement
     *   dans `Download/LayaOmni/Keys/`.
     * - `wipe = false` : lecture seule, rien n'est effacé — c'est le cas
     *   de `Download/Sauvegarde_pour_Laya/Keys/` (auto-restauration).
     * - `onlyIfAbsent = true` : une clé déjà présente dans le coffre
     *   n'est jamais écrasée (la sauvegarde ne fait que combler les
     *   manques) ; les clés multi-tokens (HF, Gemini) sont fusionnées
     *   par union, sans doublon.
     */
    private fun importKeysFromKeysDir(
        dir: File = storageGuard.keysImportDir,
        wipe: Boolean = true,
        onlyIfAbsent: Boolean = false
    ): SecretImportReport {
        val imported = mutableListOf<String>()
        val wiped = mutableListOf<String>()
        if (!dir.exists()) return SecretImportReport()
        for ((fileName, vaultKey, multi) in keyImportMap) {
            val lines = readKeyLinesFromDir(dir, fileName)
            if (lines.isEmpty()) continue
            if (multi) {
                val tokens = lines.flatMap { it.split(Regex("[,;\\s]+")) }
                    .map { it.trim() }.filter { it.isNotBlank() }
                val merged = (getSecret(vaultKey).orEmpty()
                    .split(Regex("[,;\\r\\n\\s]+")).map { it.trim() }.filter { it.isNotBlank() } + tokens)
                    .distinct()
                if (merged.isNotEmpty()) {
                    putSecret(vaultKey, merged.joinToString(","))
                    imported += vaultKey
                }
            } else {
                if (onlyIfAbsent && hasSecret(vaultKey)) continue
                val value = lines.firstOrNull().orEmpty()
                if (value.isNotBlank()) {
                    // Un fichier déposé explicitement fait foi (rotation de clé).
                    putSecret(vaultKey, value)
                    imported += vaultKey
                }
            }
            if (wipe) {
                // Effacement sécurisé du fichier en clair, que l'import ait réussi ou non.
                val target = File(dir, fileName).takeIf { it.exists() }
                    ?: dir.listFiles()?.firstOrNull { it.isFile && it.name.equals(fileName, ignoreCase = true) }
                if (target != null && storageGuard.secureWipe(target)) wiped += target.name
            }
        }
        // Cas spécial Gemini : le fichier peut être sans extension (`Gemini`,
        // `Gemini.txt`) ou un DOSSIER `Gemini/` contenant plusieurs clés.
        val geminiKeys = collectGeminiKeys(dir)
        if (geminiKeys.isNotEmpty()) {
            val merged = (getSecret("gemini_api_keys").orEmpty()
                .split(Regex("[,;\\r\\n\\s]+")).map { it.trim() }.filter { it.isNotBlank() } + geminiKeys)
                .distinct()
            putSecret("gemini_api_keys", merged.joinToString(","))
            imported += "gemini_api_keys"
            if (wipe) {
                listOf("Gemini", "Gemini.txt").forEach { name ->
                    val t = File(dir, name).takeIf { it.exists() }
                        ?: dir.listFiles()?.firstOrNull { it.isFile && it.name.equals(name, ignoreCase = true) }
                    if (t != null && storageGuard.secureWipe(t)) wiped += t.name
                }
                dir.listFiles()?.firstOrNull { it.isDirectory && it.name.equals("Gemini", ignoreCase = true) }
                    ?.let { geminiDir ->
                        geminiDir.listFiles()?.forEach { f ->
                            if (f.isFile && storageGuard.secureWipe(f)) wiped += "Gemini/${f.name}"
                        }
                        runCatching { geminiDir.delete() }
                    }
            }
        }
        return SecretImportReport(importedKeys = imported.distinct(), wipedFiles = wiped)
    }

    /** Collecte les clés Gemini depuis un fichier `Gemini[.txt]` ou un dossier `Gemini/`. */
    private fun collectGeminiKeys(dir: File): List<String> {
        val keys = mutableListOf<String>()
        fun addLines(lines: List<String>) {
            keys += lines.flatMap { it.split(Regex("[,;\\s]+")) }.map { it.trim() }.filter { it.isNotBlank() }
        }
        addLines(readKeyLinesFromDir(dir, "Gemini"))
        addLines(readKeyLinesFromDir(dir, "Gemini.txt"))
        val geminiDir = dir.listFiles()?.firstOrNull { it.isDirectory && it.name.equals("Gemini", ignoreCase = true) }
        geminiDir?.listFiles()?.filter { it.isFile }?.forEach { f ->
            addLines(runCatching { f.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
                .map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") })
        }
        return keys.distinct()
    }

    /** Clés de `config_laya.txt` -> clés du coffre. */
    private val legacyConfigSecretKeys: Map<String, String> = mapOf(
        "GEMINI_KEYS" to "gemini_api_keys",
        "GITHUB_PAT" to "github_pat",
        "HF_TOKENS" to "hf_tokens",
        "HORDE_KEY" to "horde_key",
        "POLLINATIONS_KEY" to "pollinations_key",
        "TOGETHER_KEY" to "together_key",
        "CF_ACCOUNT_ID" to "cf_account_id",
        "CF_API_TOKEN" to "cf_api_token",
        "FAL_KEY" to "fal_key",
        "SEGMIND_KEY" to "segmind_key",
        "HERE_API_KEY" to "here_api_key",
        "GROQ_KEY" to "groq_key",
        "OPENROUTER_KEY" to "openrouter_key",
        "AGNES_KEY" to "agnes_key"
    )

    /**
     * Import d'un `config_laya.txt`.
     *
     * - Par défaut : le fichier de `Download/LayaOmni/`, effacé après
     *   migration (même en cas d'erreur de parsing partielle : les
     *   valeurs déjà lues sont dans le coffre).
     * - `wipe = false` + `onlyIfAbsent = true` : lecture seule de la
     *   sauvegarde (`Sauvegarde_pour_Laya/config_laya.txt`), sans jamais
     *   écraser une clé déjà dans le coffre ; les paramètres non secrets
     *   ne sont appliqués que s'ils sont encore vides.
     */
    private fun importLegacyConfigTxt(
        file: File = storageGuard.legacyConfigTxtFile,
        wipe: Boolean = true,
        onlyIfAbsent: Boolean = false
    ): SecretImportReport {
        if (!file.exists() || !file.canRead()) return SecretImportReport()
        val importedKeys = mutableListOf<String>()
        val importedSettings = mutableListOf<String>()
        runCatching {
            val map = file.readLines(Charsets.UTF_8)
                .filter { "=" in it && !it.trimStart().startsWith("#") }
                .associate { val idx = it.indexOf('='); it.substring(0, idx).trim() to it.substring(idx + 1).trim() }

            for ((configKey, vaultKey) in legacyConfigSecretKeys) {
                val value = map[configKey]?.takeIf { it.isNotBlank() } ?: continue
                if (vaultKey == "hf_tokens") {
                    // Tokens additifs : fusion par union, sans doublon.
                    val merged = (getSecret(vaultKey).orEmpty()
                        .split(Regex("[,;\\r\\n\\s]+")).map { it.trim() }.filter { it.isNotBlank() } +
                        value.split(Regex("[,;\\s]+")).map { it.trim() }.filter { it.isNotBlank() })
                        .distinct()
                    if (merged.isNotEmpty()) {
                        putSecret(vaultKey, merged.joinToString(","))
                        importedKeys += vaultKey
                    }
                    continue
                }
                if (onlyIfAbsent && hasSecret(vaultKey)) continue
                putSecret(vaultKey, value)
                importedKeys += vaultKey
            }
            // AGNES_BASE_URL était stockée (à tort) comme secret : elle migre
            // vers les paramètres non secrets, puis le secret est supprimé.
            map["AGNES_BASE_URL"]?.takeIf { it.isNotBlank() }?.let { url ->
                if (!onlyIfAbsent || settingsStore.load().agnesBaseUrl.isBlank()) {
                    settingsStore.update { it.copy(agnesBaseUrl = url) }
                    importedSettings += "agnesBaseUrl"
                }
                deleteSecret("agnes_base_url")
            }
            applyLegacySettingsMap(map, importedSettings, onlyIfBlank = onlyIfAbsent)
        }
        val wiped = if (wipe && storageGuard.secureWipe(file)) listOf(file.name) else emptyList()
        return SecretImportReport(
            importedKeys = importedKeys.distinct(),
            importedSettings = importedSettings.distinct(),
            wipedFiles = wiped
        )
    }

    /**
     * Auto-restauration (LECTURE SEULE) depuis un dossier de sauvegarde
     * externe, typiquement `Download/Sauvegarde_pour_Laya/`.
     * Les clés de `config_laya.txt` et de `Keys/` sont chiffrées dans le
     * coffre sans jamais écraser une clé existante, et AUCUN fichier de
     * la sauvegarde n'est modifié ni effacé.
     */
    fun importFromBackupDir(backupDir: File): SecretImportReport {
        return runCatching {
            val configReport = runCatching {
                importLegacyConfigTxt(File(backupDir, "config_laya.txt"), wipe = false, onlyIfAbsent = true)
            }.getOrDefault(SecretImportReport())
            val keysReport = runCatching {
                importKeysFromKeysDir(File(backupDir, "Keys"), wipe = false, onlyIfAbsent = true)
            }.getOrDefault(SecretImportReport())
            SecretImportReport(
                importedKeys = (configReport.importedKeys + keysReport.importedKeys).distinct(),
                importedSettings = configReport.importedSettings.distinct(),
                wipedFiles = emptyList()
            )
        }.getOrDefault(SecretImportReport())
    }

    /** Applique les clés non secrètes d'une carte `config_laya.txt` aux paramètres.
     *  Avec `onlyIfBlank = true` (restauration depuis sauvegarde), un
     *  paramètre n'est complété que s'il est encore vide : la sauvegarde
     *  ne remplace jamais un réglage existant. */
    private fun applyLegacySettingsMap(map: Map<String, String>, importedSettings: MutableList<String>, onlyIfBlank: Boolean = false) {
        val current = settingsStore.load()
        var next = current
        fun str(key: String, currentValue: () -> String, apply: (String) -> LayaSettings) {
            if (onlyIfBlank && currentValue().isNotBlank()) return
            map[key]?.takeIf { it.isNotBlank() }?.let { next = apply(it); importedSettings += key }
        }
        str("GROQ_BASE_URL", { next.groqBaseUrl }) { next.copy(groqBaseUrl = it) }
        str("OPENROUTER_BASE_URL", { next.openRouterBaseUrl }) { next.copy(openRouterBaseUrl = it) }
        str("AGNES_VIDEO_MODEL", { next.agnesVideoModel }) { next.copy(agnesVideoModel = it) }
        str("IMAGE_ENGINES_ORDER", { next.imageEnginesOrder.joinToString(",") }) {
            next.copy(imageEnginesOrder = it.split(",").map { e -> e.trim() }.filter { e -> e.isNotBlank() })
        }
        str("GEMMA_MODEL_PATH", { next.gemmaModelPath }) { next.copy(gemmaModelPath = it) }
        str("MEDICAL_DB_PATH", { next.medicalDbPath }) { next.copy(medicalDbPath = it) }
        str("PINNED_SKILLS", { next.pinnedSkillIds.joinToString(",") }) {
            next.copy(pinnedSkillIds = it.split(",").map { e -> e.trim() }.filter { e -> e.isNotBlank() }.toSet())
        }
        str("ORCHESTRATOR_MODEL", { next.orchestratorModelId }) { next.copy(orchestratorModelId = it) }
        str("TTS_VOICE", { next.ttsVoiceName }) { next.copy(ttsVoiceName = it) }
        str("EXEC_MODE", { next.execMode }) { next.copy(execMode = it) }
        str("THEME_MODE", { next.themeMode }) { next.copy(themeMode = it) }
        str("LLM_BACKEND", { next.llmBackend }) { next.copy(llmBackend = it) }
        if (onlyIfBlank) {
            if (next != current) settingsStore.save(next)
            return
        }
        map["MEMORY_ENABLED"]?.toBooleanStrictOrNull()?.let { next = next.copy(memoryEnabled = it); importedSettings += "MEMORY_ENABLED" }
        map["LLM_MAX_TOKENS"]?.toIntOrNull()?.let { next = next.copy(llmMaxTokens = it); importedSettings += "LLM_MAX_TOKENS" }
        map["LLM_MAX_PROMPT"]?.toIntOrNull()?.let { next = next.copy(llmMaxPromptChars = it); importedSettings += "LLM_MAX_PROMPT" }
        map["LLM_TEMP"]?.toFloatOrNull()?.let { next = next.copy(llmTemperature = it); importedSettings += "LLM_TEMP" }
        map["LLM_TOPK"]?.toIntOrNull()?.let { next = next.copy(llmTopK = it); importedSettings += "LLM_TOPK" }
        map["LLM_TOPP"]?.toFloatOrNull()?.let { next = next.copy(llmTopP = it); importedSettings += "LLM_TOPP" }
        map["LLM_UNLOAD_SEC"]?.toIntOrNull()?.let { next = next.copy(llmAutoUnloadSec = it); importedSettings += "LLM_UNLOAD_SEC" }
        if (next != current) settingsStore.save(next)
    }

    /**
     * Migre les anciens paramètres en clair stockés dans les SharedPreferences
     * `laya_vault_enc` vers `System/laya_settings.json`, puis les supprime
     * des préférences. Les secrets chiffrés ne sont pas touchés.
     */
    private fun migrateLegacyPlainPrefs() {
        val current = settingsStore.load()
        var next = current
        var changed = false
        val editor = prefs.edit()
        fun strPref(key: String, apply: (String) -> LayaSettings) {
            val value = prefs.getString(key, null)?.takeIf { it.isNotBlank() } ?: return
            next = apply(value); changed = true; editor.remove(key)
        }
        strPref("groq_base_url") { next.copy(groqBaseUrl = it) }
        strPref("openrouter_base_url") { next.copy(openRouterBaseUrl = it) }
        strPref("agnes_video_model") { next.copy(agnesVideoModel = it) }
        strPref("image_engines_order") {
            next.copy(imageEnginesOrder = it.split(",").map { e -> e.trim() }.filter { e -> e.isNotBlank() })
        }
        strPref("gemma_model_path") { next.copy(gemmaModelPath = it) }
        strPref("medical_db_path") { next.copy(medicalDbPath = it) }
        strPref("pinned_skills") {
            next.copy(pinnedSkillIds = it.split(",").map { e -> e.trim() }.filter { e -> e.isNotBlank() }.toSet())
        }
        strPref("orchestrator_model_id") { next.copy(orchestratorModelId = it) }
        strPref("tts_voice_name") { next.copy(ttsVoiceName = it) }
        strPref("exec_mode") { next.copy(execMode = it) }
        strPref("theme_mode") { next.copy(themeMode = it) }
        strPref("llm_backend") { next.copy(llmBackend = it) }
        if (prefs.contains("cognitive_memory_enabled")) {
            next = next.copy(memoryEnabled = prefs.getBoolean("cognitive_memory_enabled", false))
            changed = true; editor.remove("cognitive_memory_enabled")
        }
        if (prefs.contains("llm_max_tokens")) {
            next = next.copy(llmMaxTokens = prefs.getInt("llm_max_tokens", next.llmMaxTokens))
            changed = true; editor.remove("llm_max_tokens")
        }
        if (prefs.contains("llm_max_prompt")) {
            next = next.copy(llmMaxPromptChars = prefs.getInt("llm_max_prompt", next.llmMaxPromptChars))
            changed = true; editor.remove("llm_max_prompt")
        }
        if (prefs.contains("llm_temp")) {
            next = next.copy(llmTemperature = prefs.getFloat("llm_temp", next.llmTemperature))
            changed = true; editor.remove("llm_temp")
        }
        if (prefs.contains("llm_topk")) {
            next = next.copy(llmTopK = prefs.getInt("llm_topk", next.llmTopK))
            changed = true; editor.remove("llm_topk")
        }
        if (prefs.contains("llm_topp")) {
            next = next.copy(llmTopP = prefs.getFloat("llm_topp", next.llmTopP))
            changed = true; editor.remove("llm_topp")
        }
        if (prefs.contains("llm_unload_sec")) {
            next = next.copy(llmAutoUnloadSec = prefs.getInt("llm_unload_sec", next.llmAutoUnloadSec))
            changed = true; editor.remove("llm_unload_sec")
        }
        // L'ancienne URL Agnès stockée comme secret migre vers les paramètres.
        getSecret("agnes_base_url")?.takeIf { it.isNotBlank() }?.let { url ->
            next = next.copy(agnesBaseUrl = url); changed = true
            editor.remove("agnes_base_url")
        }
        editor.apply()
        if (changed) settingsStore.save(next)
    }

    /**
     * Importe une seule fois par appel les secrets en clair encore présents
     * (`Keys/` puis `config_laya.txt`), les chiffre, puis efface les
     * fichiers en clair. Appelé à l'initialisation et à chaque reprise
     * (pour prendre en compte une clé déposée entre-temps).
     */
    fun importLegacySecretsIfPresent(): SecretImportReport {
        // CORRECTIF DÉMARRAGE : un fichier de clé illisible ou un Keystore
        // indisponible ne doit jamais faire crasher le lancement.
        return runCatching {
            synchronized(importLock) {
                settingsStore.ensureSeeded()
                runCatching { migrateLegacyPlainPrefs() }
                // Keys/ avait la priorité de lecture historique : il est importé en dernier.
                val configReport = runCatching { importLegacyConfigTxt() }.getOrDefault(SecretImportReport())
                val keysReport = runCatching { importKeysFromKeysDir() }.getOrDefault(SecretImportReport())
                SecretImportReport(
                    importedKeys = (configReport.importedKeys + keysReport.importedKeys).distinct(),
                    importedSettings = configReport.importedSettings.distinct(),
                    wipedFiles = (configReport.wipedFiles + keysReport.wipedFiles).distinct()
                )
            }
        }.getOrDefault(SecretImportReport())
    }

    /**
     * Compatibilité : ancien nom. Ne lit plus `config_laya.txt` comme source
     * d'exécution : il déclenche l'import sécurisé (chiffrement + effacement).
     */
    @Deprecated(
        "La source d'exécution est le coffre chiffré. Cette méthode ne fait " +
            "plus que l'import sécurisé des secrets en clair restants.",
        ReplaceWith("importLegacySecretsIfPresent()")
    )
    fun loadFromConfigTxtIfPresent() {
        importLegacySecretsIfPresent()
    }

    /** Persiste les paramètres NON secrets (aucun secret n'est écrit ici). */
    fun persistNonSecretSettings() {
        settingsStore.ensureSeeded()
    }

    /**
     * Compatibilité : ancien nom. N'écrit PLUS AUCUN secret en clair.
     * Importe d'abord ce qui traîne en clair, puis persiste les paramètres
     * non secrets dans `System/laya_settings.json`.
     */
    @Deprecated(
        "Plus aucun export de secret en clair. Utilisez persistNonSecretSettings().",
        ReplaceWith("persistNonSecretSettings()")
    )
    fun syncToConfigTxt() {
        importLegacySecretsIfPresent()
        persistNonSecretSettings()
    }

    // ------------------------------------------------------------------
    // Clés — lecture EXCLUSIVEMENT depuis le coffre chiffré
    // ------------------------------------------------------------------

    fun getGeminiApiKeys(): List<String> = getGeminiKeysRaw()
        .split(Regex("[,;\\r\\n\\s]+"))
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()

    fun getGeminiKeysRaw(): String = getSecret("gemini_api_keys") ?: getSecret("gemini_api_key").orEmpty()
    fun setGeminiKeysRaw(v: String) { putSecret("gemini_api_keys", v); persistNonSecretSettings() }

    // Extraction du module Emploi / Carrière / Outlook IMAP (2026-12-09) :
    // FT_CLIENT_ID, FT_CLIENT_SECRET, OUTLOOK_EMAIL et
    // OUTLOOK_REFRESH_TOKEN sont supprimés avec le module. Les secrets
    // déjà chiffrés sous ces clés restent inertes dans le coffre et ne
    // sont plus jamais lus.
    fun getGithubPat(): String = getSecret("github_pat").orEmpty()
    fun setGithubPat(v: String) { putSecret("github_pat", v); persistNonSecretSettings() }

    fun getAgnesKey(): String = getSecret("agnes_key").orEmpty()
    fun setAgnesKey(v: String) { putSecret("agnes_key", v); persistNonSecretSettings() }

    fun getGroqKey(): String = getSecret("groq_key").orEmpty()
    fun setGroqKey(v: String) { putSecret("groq_key", v); persistNonSecretSettings() }

    fun getOpenRouterKey(): String = getSecret("openrouter_key").orEmpty()
    fun setOpenRouterKey(v: String) { putSecret("openrouter_key", v); persistNonSecretSettings() }

    fun getHereKey(): String = getSecret("here_api_key").orEmpty()
    fun setHereKey(v: String) { putSecret("here_api_key", v); persistNonSecretSettings() }

    fun getHfTokens(): List<String> {
        return getSecret("hf_tokens").orEmpty()
            .split(Regex("[,;\\r\\n\\s]+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    fun setHfTokens(tokens: List<String>) {
        putSecret("hf_tokens", tokens.map { it.trim() }.filter { it.isNotBlank() }.distinct().joinToString(","))
        persistNonSecretSettings()
    }

    /**
     * Clé AI Horde : clé personnelle du coffre, sinon clé anonyme PUBLIQUE
     * définie dans `defaults.json` (aucune clé réelle codée en dur ici).
     */
    fun getHordeKey(): String =
        getSecret("horde_key").orEmpty().ifBlank { settings().hordeAnonymousKey }

    fun setHordeKey(v: String) { putSecret("horde_key", v); persistNonSecretSettings() }

    fun getPollinationsKey(): String = getSecret("pollinations_key").orEmpty()
    fun setPollinationsKey(v: String) { putSecret("pollinations_key", v); persistNonSecretSettings() }

    fun getTogetherKey(): String = getSecret("together_key").orEmpty()
    fun setTogetherKey(v: String) { putSecret("together_key", v); persistNonSecretSettings() }
    fun getCfAccountId(): String = getSecret("cf_account_id").orEmpty()
    fun setCfAccountId(v: String) { putSecret("cf_account_id", v); persistNonSecretSettings() }
    fun getCfApiToken(): String = getSecret("cf_api_token").orEmpty()
    fun setCfApiToken(v: String) { putSecret("cf_api_token", v); persistNonSecretSettings() }

    fun getFalKey(): String = getSecret("fal_key").orEmpty()
    fun setFalKey(v: String) { putSecret("fal_key", v); persistNonSecretSettings() }

    fun getSegmindKey(): String = getSecret("segmind_key").orEmpty()
    fun setSegmindKey(v: String) { putSecret("segmind_key", v); persistNonSecretSettings() }

    // ------------------------------------------------------------------
    // Paramètres non secrets — lus dans LayaSettings (JSON, modifiable à chaud)
    // ------------------------------------------------------------------

    private fun settings(): LayaSettings = settingsStore.load()

    fun getGroqBaseUrl(): String = settings().groqBaseUrl
    fun setGroqBaseUrl(v: String) {
        settingsStore.update { it.copy(groqBaseUrl = v.trim()) }
    }

    fun getOpenRouterBaseUrl(): String = settings().openRouterBaseUrl
    fun setOpenRouterBaseUrl(v: String) {
        settingsStore.update { it.copy(openRouterBaseUrl = v.trim()) }
    }

    fun getAgnesBaseUrl(): String = settings().agnesBaseUrl
    fun setAgnesBaseUrl(v: String) {
        settingsStore.update { it.copy(agnesBaseUrl = v.trim()) }
    }

    fun getAgnesVideoModel(): String = settings().agnesVideoModel
    fun setAgnesVideoModel(v: String) {
        settingsStore.update { it.copy(agnesVideoModel = v.trim()) }
    }

    fun getImageEnginesOrder(): List<String> {
        val order = settings().imageEnginesOrder.map { it.trim() }.filter { it.isNotBlank() }
        return order.ifEmpty { settingsStore.assetDefaults().imageEnginesOrder }
    }

    /** Suffixe de prompt image pour un style décidé en Passe 1.
     *  Lu dans `defaults.json` / `laya_settings.json`
     *  (`imageStyleSuffixes`) : aucun fragment anglais en dur ici. */
    fun getImageStyleSuffix(styleName: String): String =
        runCatching { settingsStore.load().imageStyleSuffixes[styleName.uppercase().trim()] }.getOrNull()
            ?: runCatching { settingsStore.assetDefaults().imageStyleSuffixes[styleName.uppercase().trim()] }.getOrNull()
            ?: ""

    // ------------------------------------------------------------------
    // Découverte des modèles à la source — sources lues dans
    // `defaults.json` / `laya_settings.json`, jamais codées en dur.
    // Repli sur les défauts de l'asset quand le réglage est vide.
    // ------------------------------------------------------------------

    /** URL de l'annuaire des API Google (`discovery/v1/apis`). */
    fun getDiscoveryDirectoryUrl(): String =
        settings().discoveryDirectoryUrl.takeIf { it.isNotBlank() }
            ?: settingsStore.assetDefaults().discoveryDirectoryUrl

    /** Nom de l'API à chercher dans l'annuaire (défaut en config). */
    fun getDiscoveryApiName(): String =
        settings().discoveryApiName.takeIf { it.isNotBlank() }
            ?: settingsStore.assetDefaults().discoveryApiName

    /** URLs des documents de découverte (`$discovery/rest?version=…`). */
    fun getDiscoveryDocUrls(): List<String> {
        val urls = settings().discoveryDocUrls.map { it.trim() }.filter { it.isNotBlank() }
        return urls.ifEmpty { settingsStore.assetDefaults().discoveryDocUrls }
    }

    /** Plafond de pages suivies via `nextPageToken` (0 = sans plafond). */
    fun getDiscoveryMaxPages(): Int =
        settings().discoveryMaxPages.takeIf { it > 0 }
            ?: settingsStore.assetDefaults().discoveryMaxPages

    /** Chemin de l'endpoint de décision structurée officiel (Beta). */
    fun getDecisionsEndpointPath(): String =
        settings().decisionsEndpointPath.takeIf { it.isNotBlank() }
            ?: settingsStore.assetDefaults().decisionsEndpointPath

    /** Chemin du service Live bidirectionnel (`{version}` à substituer). */
    fun getLiveBidiServicePath(): String =
        settings().liveBidiServicePath.takeIf { it.isNotBlank() }
            ?: settingsStore.assetDefaults().liveBidiServicePath

    fun setImageEnginesOrder(csv: String) {
        settingsStore.update {
            it.copy(imageEnginesOrder = csv.split(",").map { e -> e.trim() }.filter { e -> e.isNotBlank() })
        }
    }

    fun getExecutionMode(): ExecutionMode =
        runCatching { ExecutionMode.valueOf(settings().execMode) }.getOrDefault(ExecutionMode.CLOUD_AUTO)
    fun setExecutionMode(m: ExecutionMode) {
        settingsStore.update { it.copy(execMode = m.name) }
    }

    fun getThemeMode(): AppThemeMode =
        runCatching { AppThemeMode.valueOf(settings().themeMode) }.getOrDefault(AppThemeMode.SYSTEM)
    fun setThemeMode(t: AppThemeMode) {
        settingsStore.update { it.copy(themeMode = t.name) }
    }

    fun getLocalModelPath(): String = settings().gemmaModelPath
    fun setLocalModelPath(path: String) {
        settingsStore.update { it.copy(gemmaModelPath = path.trim()) }
    }
    fun getMedicalDbPath(): String = settings().medicalDbPath
    fun setMedicalDbPath(path: String) {
        settingsStore.update { it.copy(medicalDbPath = path.trim()) }
    }

    fun chatDir(): File = storageGuard.chatDir
    fun imagesDir(): File = storageGuard.imagesDir
    fun videosDir(): File = storageGuard.videosDir
    fun studioDir(): File = storageGuard.studioDir
    fun audioDir(): File = storageGuard.audioDir
    fun keysDir(): File = storageGuard.keysImportDir
    fun unzippedDir(): File = storageGuard.unzippedDir

    fun getLastProbeDay(): String = prefs.getString("last_probe_pt_day", "").orEmpty()
    fun setLastProbeDay(day: String) { prefs.edit().putString("last_probe_pt_day", day).apply() }

    fun getOrchestratorModelId(): String = settings().orchestratorModelId
    fun setOrchestratorModelId(id: String) {
        settingsStore.update { it.copy(orchestratorModelId = id.trim()) }
    }

    fun getTtsVoiceName(): String =
        settings().ttsVoiceName.ifBlank { settingsStore.assetDefaults().ttsVoiceName }
    fun setTtsVoiceName(v: String) {
        settingsStore.update { it.copy(ttsVoiceName = v.trim()) }
    }

    fun getMemoryEnabled(): Boolean = settings().memoryEnabled
    fun setMemoryEnabled(v: Boolean) {
        settingsStore.update { it.copy(memoryEnabled = v) }
    }

    fun getPinnedSkillIds(): Set<String> = settings().pinnedSkillIds

    fun setPinnedSkillIds(ids: Set<String>) {
        settingsStore.update { it.copy(pinnedSkillIds = ids) }
    }

    fun togglePinnedSkill(skillId: String): Set<String> {
        val next = getPinnedSkillIds().toMutableSet()
        if (!next.add(skillId)) next.remove(skillId)
        setPinnedSkillIds(next)
        return next
    }

    fun getLocalLlmConfig(): LocalLlmConfig {
        val s = settings()
        return LocalLlmConfig(
            backend = runCatching { LocalBackendChoice.valueOf(s.llmBackend) }.getOrDefault(LocalBackendChoice.GPU),
            maxNumTokens = s.llmMaxTokens.coerceIn(s.llmMinTokens, s.llmMaxTokensLimit),
            maxPromptChars = s.llmMaxPromptChars.coerceIn(s.llmMinPromptChars, s.llmMaxPromptCharsLimit),
            temperature = s.llmTemperature.coerceIn(0.0f, s.llmMaxTemperature),
            topK = s.llmTopK.coerceIn(1, s.llmMaxTopK),
            topP = s.llmTopP.coerceIn(s.llmMinTopP, 1.0f),
            autoUnloadSec = s.llmAutoUnloadSec.coerceIn(s.llmMinUnloadSec, s.llmMaxUnloadSec)
        )
    }

    fun saveLocalLlmConfig(c: LocalLlmConfig) {
        settingsStore.update {
            it.copy(
                llmBackend = c.backend.name,
                llmMaxTokens = c.maxNumTokens,
                llmMaxPromptChars = c.maxPromptChars,
                llmTemperature = c.temperature,
                llmTopK = c.topK,
                llmTopP = c.topP,
                llmAutoUnloadSec = c.autoUnloadSec
            )
        }
    }
}
