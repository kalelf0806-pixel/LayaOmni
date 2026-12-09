package com.bennoura.laya.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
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

class SecretVault(context: Context, private val storageGuard: StorageGuard) {
    private val prefs = context.applicationContext.getSharedPreferences("laya_vault_enc", Context.MODE_PRIVATE)
    private val alias = "LayaMasterKey_AES256"

    init { loadFromConfigTxtIfPresent() }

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
        if (value.isBlank()) { prefs.edit().remove(key).apply(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, getOrCreateKey()) }
        val payload = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        prefs.edit().putString(key, payload).apply()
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

    private fun readRawKeyLinesFromKeysDir(fileName: String): List<String> = runCatching {
        val dir = storageGuard.keysDir
        val exact = File(dir, fileName)
        val target = if (exact.exists() && exact.canRead()) exact
        else dir.listFiles()?.firstOrNull { it.isFile && it.name.equals(fileName, ignoreCase = true) }
        if (target == null || !target.exists() || !target.canRead()) return emptyList()
        target.readLines(Charsets.UTF_8)
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
    }.getOrDefault(emptyList())

    private fun readRawKeyFromKeysDir(fileName: String): String =
        readRawKeyLinesFromKeysDir(fileName).firstOrNull().orEmpty()

    fun getGeminiApiKeys(): List<String> = getGeminiKeysRaw()
        .split(Regex("[,;\\r\\n\\s]+"))
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()

    fun getGeminiKeysRaw(): String = getSecret("gemini_api_keys") ?: getSecret("gemini_api_key").orEmpty()
    fun setGeminiKeysRaw(v: String) { putSecret("gemini_api_keys", v); syncToConfigTxt() }

    fun getFtClientId(): String = getSecret("ft_client_id").orEmpty()
    fun setFtClientId(v: String) { putSecret("ft_client_id", v); syncToConfigTxt() }
    fun getFtClientSecret(): String = getSecret("ft_client_secret").orEmpty()
    fun setFtClientSecret(v: String) { putSecret("ft_client_secret", v); syncToConfigTxt() }
    fun getOutlookEmail(): String = getSecret("outlook_email").orEmpty()
    fun setOutlookEmail(v: String) { putSecret("outlook_email", v); syncToConfigTxt() }
    fun getOutlookRefreshToken(): String? = getSecret("outlook_refresh_token")
    fun setOutlookRefreshToken(v: String) { putSecret("outlook_refresh_token", v); syncToConfigTxt() }
    fun getGithubPat(): String = getSecret("github_pat").orEmpty()
    fun setGithubPat(v: String) { putSecret("github_pat", v); syncToConfigTxt() }

    // Clés brutes lues depuis Download/LayaOmni/Keys/ (avec repli sur coffre chiffré / config_laya.txt)
    fun getAgnesKey(): String = readRawKeyFromKeysDir("Agnes.txt").ifBlank { getSecret("agnes_key").orEmpty() }
    fun setAgnesKey(v: String) { putSecret("agnes_key", v); syncToConfigTxt() }

    fun getGroqKey(): String = readRawKeyFromKeysDir("groq.txt").ifBlank { getSecret("groq_key").orEmpty() }
    fun setGroqKey(v: String) { putSecret("groq_key", v); syncToConfigTxt() }

    fun getOpenRouterKey(): String = readRawKeyFromKeysDir("openrouter.txt").ifBlank { getSecret("openrouter_key").orEmpty() }
    fun setOpenRouterKey(v: String) { putSecret("openrouter_key", v); syncToConfigTxt() }

    fun getHereKey(): String = readRawKeyFromKeysDir("here.txt").ifBlank { getSecret("here_api_key").orEmpty() }
    fun setHereKey(v: String) { putSecret("here_api_key", v); syncToConfigTxt() }

    fun getHfTokens(): List<String> {
        val fromFile = readRawKeyLinesFromKeysDir("hf.txt")
            .flatMap { it.split(Regex("[,;\\s]+")) }
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val fromSecret = getSecret("hf_tokens").orEmpty()
            .split(Regex("[,;\\r\\n\\s]+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        return (fromFile + fromSecret).distinct()
    }

    fun getHordeKey(): String = readRawKeyFromKeysDir("horde.txt")
        .ifBlank { getSecret("horde_key").orEmpty() }
        .ifBlank { "0000000000" }

    fun getPollinationsKey(): String = readRawKeyFromKeysDir("pollinations.txt")
        .ifBlank { getSecret("pollinations_key").orEmpty() }

    fun getTogetherKey(): String = getSecret("together_key").orEmpty()
    fun getCfAccountId(): String = getSecret("cf_account_id").orEmpty()
    fun getCfApiToken(): String = readRawKeyFromKeysDir("cf.txt")
        .ifBlank { getSecret("cf_api_token").orEmpty() }

    fun getFalKey(): String = readRawKeyFromKeysDir("fal.txt")
        .ifBlank { getSecret("fal_key").orEmpty() }

    fun getSegmindKey(): String = readRawKeyFromKeysDir("segmind.txt")
        .ifBlank { getSecret("segmind_key").orEmpty() }

    // Paramètres dynamiques Providers & Modèles (aucun hardcode figé)
    fun getGroqBaseUrl(): String = prefs.getString("groq_base_url", DEFAULT_GROQ_URL).orEmpty().ifBlank { DEFAULT_GROQ_URL }
    fun setGroqBaseUrl(v: String) { prefs.edit().putString("groq_base_url", v.trim().ifBlank { DEFAULT_GROQ_URL }).apply(); syncToConfigTxt() }

    fun getOpenRouterBaseUrl(): String = prefs.getString("openrouter_base_url", DEFAULT_OPENROUTER_URL).orEmpty().ifBlank { DEFAULT_OPENROUTER_URL }
    fun setOpenRouterBaseUrl(v: String) { prefs.edit().putString("openrouter_base_url", v.trim().ifBlank { DEFAULT_OPENROUTER_URL }).apply(); syncToConfigTxt() }

    fun getAgnesBaseUrl(): String = (getSecret("agnes_base_url") ?: prefs.getString("agnes_base_url", DEFAULT_AGNES_URL)).orEmpty().ifBlank { DEFAULT_AGNES_URL }
    fun setAgnesBaseUrl(v: String) { val clean = v.trim().ifBlank { DEFAULT_AGNES_URL }; putSecret("agnes_base_url", clean); prefs.edit().putString("agnes_base_url", clean).apply(); syncToConfigTxt() }

    fun getAgnesVideoModel(): String = prefs.getString("agnes_video_model", DEFAULT_AGNES_VIDEO_MODEL).orEmpty().ifBlank { DEFAULT_AGNES_VIDEO_MODEL }
    fun setAgnesVideoModel(v: String) { prefs.edit().putString("agnes_video_model", v.trim().ifBlank { DEFAULT_AGNES_VIDEO_MODEL }).apply(); syncToConfigTxt() }

    fun getImageEnginesOrder(): List<String> = prefs.getString("image_engines_order", DEFAULT_IMAGE_ENGINES)
        .orEmpty()
        .split(",")
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .ifEmpty { DEFAULT_IMAGE_ENGINES.split(",") }

    fun setImageEnginesOrder(csv: String) {
        prefs.edit().putString("image_engines_order", csv.trim().ifBlank { DEFAULT_IMAGE_ENGINES }).apply()
        syncToConfigTxt()
    }

    fun getExecutionMode(): ExecutionMode = runCatching { ExecutionMode.valueOf(prefs.getString("exec_mode", ExecutionMode.CLOUD_AUTO.name)!!) }.getOrDefault(ExecutionMode.CLOUD_AUTO)
    fun setExecutionMode(m: ExecutionMode) { prefs.edit().putString("exec_mode", m.name).apply(); syncToConfigTxt() }

    fun getThemeMode(): AppThemeMode = runCatching { AppThemeMode.valueOf(prefs.getString("theme_mode", AppThemeMode.SYSTEM.name)!!) }.getOrDefault(AppThemeMode.SYSTEM)
    fun setThemeMode(t: AppThemeMode) { prefs.edit().putString("theme_mode", t.name).apply(); syncToConfigTxt() }

    fun getLocalModelPath(): String = prefs.getString("gemma_model_path", DEFAULT_GEMMA_PATH) ?: DEFAULT_GEMMA_PATH
    fun setLocalModelPath(path: String) { prefs.edit().putString("gemma_model_path", path.trim()).apply(); syncToConfigTxt() }
    fun getMedicalDbPath(): String = prefs.getString("medical_db_path", DEFAULT_MEDICAL_DB) ?: DEFAULT_MEDICAL_DB
    fun setMedicalDbPath(path: String) { prefs.edit().putString("medical_db_path", path.trim()).apply(); syncToConfigTxt() }

    fun chatDir(): File = storageGuard.chatDir
    fun imagesDir(): File = storageGuard.imagesDir
    fun videosDir(): File = storageGuard.videosDir
    fun studioDir(): File = storageGuard.studioDir
    fun audioDir(): File = storageGuard.audioDir
    fun keysDir(): File = storageGuard.keysDir
    fun unzippedDir(): File = storageGuard.unzippedDir

    fun getLastProbeDay(): String = prefs.getString("last_probe_pt_day", "").orEmpty()
    fun setLastProbeDay(day: String) { prefs.edit().putString("last_probe_pt_day", day).apply() }

    fun getOrchestratorModelId(): String = prefs.getString("orchestrator_model_id", "").orEmpty()
    fun setOrchestratorModelId(id: String) { prefs.edit().putString("orchestrator_model_id", id.trim()).apply(); syncToConfigTxt() }

    fun getTtsVoiceName(): String = prefs.getString("tts_voice_name", "Charon").orEmpty().ifBlank { "Charon" }
    fun setTtsVoiceName(v: String) { prefs.edit().putString("tts_voice_name", v.trim()).apply(); syncToConfigTxt() }

    fun getMemoryEnabled(): Boolean = prefs.getBoolean("cognitive_memory_enabled", false)
    fun setMemoryEnabled(v: Boolean) { prefs.edit().putBoolean("cognitive_memory_enabled", v).apply(); syncToConfigTxt() }

    fun getPinnedSkillIds(): Set<String> {
        val raw = prefs.getString("pinned_skills", null) ?: return DEFAULT_PINNED_SKILLS
        return raw.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
    }

    fun setPinnedSkillIds(ids: Set<String>) {
        prefs.edit().putString("pinned_skills", ids.joinToString(",")).apply()
        syncToConfigTxt()
    }

    fun togglePinnedSkill(skillId: String): Set<String> {
        val next = getPinnedSkillIds().toMutableSet()
        if (!next.add(skillId)) next.remove(skillId)
        setPinnedSkillIds(next)
        return next
    }

    fun getLocalLlmConfig(): LocalLlmConfig = LocalLlmConfig(
        backend = runCatching { LocalBackendChoice.valueOf(prefs.getString("llm_backend", LocalBackendChoice.GPU.name)!!) }.getOrDefault(LocalBackendChoice.GPU),
        maxNumTokens = prefs.getInt("llm_max_tokens", 2048).coerceIn(512, 4096),
        maxPromptChars = prefs.getInt("llm_max_prompt", 4096).coerceIn(2048, 16384),
        temperature = prefs.getFloat("llm_temp", 0.2f).coerceIn(0.0f, 1.2f),
        topK = prefs.getInt("llm_topk", 40).coerceIn(1, 80),
        topP = prefs.getFloat("llm_topp", 0.95f).coerceIn(0.5f, 1.0f),
        autoUnloadSec = prefs.getInt("llm_unload_sec", 60).coerceIn(15, 600)
    )

    fun saveLocalLlmConfig(c: LocalLlmConfig) {
        prefs.edit()
            .putString("llm_backend", c.backend.name).putInt("llm_max_tokens", c.maxNumTokens)
            .putInt("llm_max_prompt", c.maxPromptChars).putFloat("llm_temp", c.temperature)
            .putInt("llm_topk", c.topK).putFloat("llm_topp", c.topP).putInt("llm_unload_sec", c.autoUnloadSec)
            .apply()
        syncToConfigTxt()
    }

    fun syncToConfigTxt() {
        runCatching {
            val c = getLocalLlmConfig()
            val lines = listOf(
                "# Configuration persistante LayaOmni",
                "EXEC_MODE=${getExecutionMode().name}",
                "THEME_MODE=${getThemeMode().name}",
                "GEMINI_KEYS=${getGeminiKeysRaw().replace("\n", ",")}",
                "FT_CLIENT_ID=${getFtClientId()}",
                "FT_CLIENT_SECRET=${getFtClientSecret()}",
                "OUTLOOK_EMAIL=${getOutlookEmail()}",
                "OUTLOOK_REFRESH_TOKEN=${getOutlookRefreshToken().orEmpty()}",
                "GITHUB_PAT=${getGithubPat()}",
                "HF_TOKENS=${getSecret("hf_tokens").orEmpty()}",
                "HORDE_KEY=${getSecret("horde_key").orEmpty()}",
                "POLLINATIONS_KEY=${getPollinationsKey()}",
                "TOGETHER_KEY=${getTogetherKey()}",
                "CF_ACCOUNT_ID=${getCfAccountId()}",
                "CF_API_TOKEN=${getSecret("cf_api_token").orEmpty()}",
                "FAL_KEY=${getSecret("fal_key").orEmpty()}",
                "SEGMIND_KEY=${getSecret("segmind_key").orEmpty()}",
                "HERE_API_KEY=${getSecret("here_api_key").orEmpty()}",
                "GROQ_KEY=${getSecret("groq_key").orEmpty()}",
                "OPENROUTER_KEY=${getSecret("openrouter_key").orEmpty()}",
                "AGNES_KEY=${getSecret("agnes_key").orEmpty()}",
                "GROQ_BASE_URL=${getGroqBaseUrl()}",
                "OPENROUTER_BASE_URL=${getOpenRouterBaseUrl()}",
                "AGNES_BASE_URL=${getAgnesBaseUrl()}",
                "AGNES_VIDEO_MODEL=${getAgnesVideoModel()}",
                "IMAGE_ENGINES_ORDER=${getImageEnginesOrder().joinToString(",")}",
                "GEMMA_MODEL_PATH=${getLocalModelPath()}",
                "MEDICAL_DB_PATH=${getMedicalDbPath()}",
                "PINNED_SKILLS=${getPinnedSkillIds().joinToString(",")}",
                "ORCHESTRATOR_MODEL=${getOrchestratorModelId()}",
                "MEMORY_ENABLED=${getMemoryEnabled()}",
                "TTS_VOICE=${getTtsVoiceName()}",
                "LLM_BACKEND=${c.backend.name}",
                "LLM_MAX_TOKENS=${c.maxNumTokens}",
                "LLM_MAX_PROMPT=${c.maxPromptChars}",
                "LLM_TEMP=${c.temperature}",
                "LLM_TOPK=${c.topK}",
                "LLM_TOPP=${c.topP}",
                "LLM_UNLOAD_SEC=${c.autoUnloadSec}"
            )
            storageGuard.configTxtFile.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
        }
    }

    fun loadFromConfigTxtIfPresent() {
        runCatching {
            val f = storageGuard.configTxtFile
            if (!f.exists() || !f.canRead()) return
            val map = f.readLines(Charsets.UTF_8)
                .filter { "=" in it && !it.trimStart().startsWith("#") }
                .associate { val idx = it.indexOf('='); it.substring(0, idx).trim() to it.substring(idx + 1).trim() }

            map["GEMINI_KEYS"]?.takeIf { it.isNotBlank() }?.let { putSecret("gemini_api_keys", it) }
            map["FT_CLIENT_ID"]?.takeIf { it.isNotBlank() }?.let { putSecret("ft_client_id", it) }
            map["FT_CLIENT_SECRET"]?.takeIf { it.isNotBlank() }?.let { putSecret("ft_client_secret", it) }
            map["OUTLOOK_EMAIL"]?.takeIf { it.isNotBlank() }?.let { putSecret("outlook_email", it) }
            map["OUTLOOK_REFRESH_TOKEN"]?.takeIf { it.isNotBlank() }?.let { putSecret("outlook_refresh_token", it) }
            map["GITHUB_PAT"]?.takeIf { it.isNotBlank() }?.let { putSecret("github_pat", it) }
            map["HF_TOKENS"]?.takeIf { it.isNotBlank() }?.let { putSecret("hf_tokens", it) }
            map["HORDE_KEY"]?.takeIf { it.isNotBlank() }?.let { putSecret("horde_key", it) }
            map["POLLINATIONS_KEY"]?.takeIf { it.isNotBlank() }?.let { putSecret("pollinations_key", it) }
            map["TOGETHER_KEY"]?.takeIf { it.isNotBlank() }?.let { putSecret("together_key", it) }
            map["CF_ACCOUNT_ID"]?.takeIf { it.isNotBlank() }?.let { putSecret("cf_account_id", it) }
            map["CF_API_TOKEN"]?.takeIf { it.isNotBlank() }?.let { putSecret("cf_api_token", it) }
            map["FAL_KEY"]?.takeIf { it.isNotBlank() }?.let { putSecret("fal_key", it) }
            map["SEGMIND_KEY"]?.takeIf { it.isNotBlank() }?.let { putSecret("segmind_key", it) }
            map["HERE_API_KEY"]?.takeIf { it.isNotBlank() }?.let { putSecret("here_api_key", it) }
            map["GROQ_KEY"]?.takeIf { it.isNotBlank() }?.let { putSecret("groq_key", it) }
            map["OPENROUTER_KEY"]?.takeIf { it.isNotBlank() }?.let { putSecret("openrouter_key", it) }
            map["AGNES_KEY"]?.takeIf { it.isNotBlank() }?.let { putSecret("agnes_key", it) }
            map["AGNES_BASE_URL"]?.takeIf { it.isNotBlank() }?.let { putSecret("agnes_base_url", it) }

            val ed = prefs.edit()
            map["GROQ_BASE_URL"]?.takeIf { it.isNotBlank() }?.let { ed.putString("groq_base_url", it) }
            map["OPENROUTER_BASE_URL"]?.takeIf { it.isNotBlank() }?.let { ed.putString("openrouter_base_url", it) }
            map["AGNES_VIDEO_MODEL"]?.takeIf { it.isNotBlank() }?.let { ed.putString("agnes_video_model", it) }
            map["IMAGE_ENGINES_ORDER"]?.takeIf { it.isNotBlank() }?.let { ed.putString("image_engines_order", it) }
            map["EXEC_MODE"]?.let { ed.putString("exec_mode", it) }
            map["THEME_MODE"]?.let { ed.putString("theme_mode", it) }
            map["GEMMA_MODEL_PATH"]?.takeIf { it.isNotBlank() }?.let { ed.putString("gemma_model_path", it) }
            map["MEDICAL_DB_PATH"]?.takeIf { it.isNotBlank() }?.let { ed.putString("medical_db_path", it) }
            map["PINNED_SKILLS"]?.takeIf { it.isNotBlank() }?.let { ed.putString("pinned_skills", it) }
            map["ORCHESTRATOR_MODEL"]?.let { ed.putString("orchestrator_model_id", it) }
            map["MEMORY_ENABLED"]?.toBooleanStrictOrNull()?.let { ed.putBoolean("cognitive_memory_enabled", it) }
            map["TTS_VOICE"]?.takeIf { it.isNotBlank() }?.let { ed.putString("tts_voice_name", it) }
            map["LLM_BACKEND"]?.let { ed.putString("llm_backend", it) }
            map["LLM_MAX_TOKENS"]?.toIntOrNull()?.let { ed.putInt("llm_max_tokens", it) }
            map["LLM_MAX_PROMPT"]?.toIntOrNull()?.let { ed.putInt("llm_max_prompt", it) }
            map["LLM_TEMP"]?.toFloatOrNull()?.let { ed.putFloat("llm_temp", it) }
            map["LLM_TOPK"]?.toIntOrNull()?.let { ed.putInt("llm_topk", it) }
            map["LLM_TOPP"]?.toFloatOrNull()?.let { ed.putFloat("llm_topp", it) }
            map["LLM_UNLOAD_SEC"]?.toIntOrNull()?.let { ed.putInt("llm_unload_sec", it) }
            ed.apply()
        }
    }

    companion object {
        const val DEFAULT_GEMMA_PATH = "/storage/emulated/0/Download/IA_Pirate/models/Google/Gemma-4/litertlm/gemma-4-E4B-it-gpu.litertlm"
        const val DEFAULT_MEDICAL_DB = "/storage/emulated/0/Download/BDDs/medical_fts.db"
        const val DEFAULT_GROQ_URL = "https://api.groq.com/openai/v1"
        const val DEFAULT_OPENROUTER_URL = "https://openrouter.ai/api/v1"
        const val DEFAULT_AGNES_URL = "https://apihub.agnes-ai.com"
        const val DEFAULT_AGNES_VIDEO_MODEL = "agnes-video-2.5-flash"
        const val DEFAULT_IMAGE_ENGINES = "CF_FLUX,FAL_FLUX,SEGMIND_FLUX,HF_API_FLUX,POLLI_SANA,HF_FLUX_SCHNELL,AI_HORDE,HF_SD35,HF_FLUX_MERGED,HF_FLUX_DEV"
        val DEFAULT_PINNED_SKILLS = setOf(
            "gemini_quota_diag",
            "device_health",
            "storage_cleaner",
            "polyglot_coder",
            "elephant_goldfish",
            "medical_fts_lookup"
        )
    }
}
