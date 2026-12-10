package com.bennoura.laya.core.storage

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.util.UUID
import org.json.JSONObject

data class FolderStats(val name: String, val path: String, val fileCount: Int, val sizeBytes: Long)

/**
 * ÉTAPES 1-2, CORRECTIF DÉMARRAGE — Stockage unique, zéro `Android/data/`.
 *
 * RÈGLE STRICTE : tout fichier de LayaOmni vit dans
 * `/storage/emulated/0/Download/LayaOmni/`. AUCUN fichier n'est écrit dans
 * `Android/data/.../files/` (ni `getExternalFilesDir()`, ni `filesDir`,
 * ni `cacheDir` pour les données de l'app). Les seules exceptions, imposées
 * par Android et hors de ce fichier, sont le Keystore + les SharedPreferences
 * chiffrées du coffre (stockage privé sécurisé du système, pas des fichiers
 * utilisateur) et `filesDir/crash_boot.txt` (diagnostic de crash précoce,
 * demandé explicitement).
 *
 * TANT QUE `MANAGE_EXTERNAL_STORAGE` N'EST PAS ACCORDÉE :
 * - [isStorageReady] vaut false ;
 * - AUCUN dossier n'est créé, AUCUN fichier n'est écrit : les accesseurs
 *   retournent les chemins cibles dans `Download/LayaOmni/` sans les créer,
 *   et l'application fonctionne en mémoire RAM uniquement
 *   ([LayaSettingsStore] garde les paramètres en RAM,
 *   [com.bennoura.laya.core.db.LayaDatabase] utilise une base en mémoire) ;
 * - dès que la permission est accordée, tout s'écrit exclusivement dans
 *   `Download/LayaOmni/` (les paramètres gardés en RAM sont alors persistés).
 *
 * Trois espaces, trois rôles, aucun mélange :
 * - SYSTÈME   : `LayaOmni/System/` — paramètres non secrets
 *   (`laya_settings.json`, `prompts/`) et journaux (`laya_debug.log`).
 * - SANDBOX   : `LayaOmni/Sandbox/` — zone isolée d'exécution des
 *   compétences / workflows générés dynamiquement. `Sandbox/Staging/` est
 *   la zone de quarantaine (Étape 3) : rien n'y est exécuté en production
 *   sans validation et approbation explicite.
 * - CONNAISSANCES : `LayaOmni/Memoire/` — base de connaissances, journal
 *   de mémoire et persona.
 *
 * - `Keys/` est un canal d'IMPORT UNIQUEMENT : on y dépose une clé en clair,
 *   [com.bennoura.laya.core.security.SecretVault] la chiffre dans le
 *   Keystore puis l'efface. Il ne faut jamais lire une clé en clair depuis
 *   ce dossier à l'exécution.
 * - `config_laya.txt` est un fichier HÉRITÉ : il n'est plus jamais écrit,
 *   il est lu une seule fois pour migration puis effacé de façon sécurisée.
 */
class StorageGuard(context: Context) {
    private val appContext = context.applicationContext

    /** Vrai uniquement quand l'écriture dans Download/LayaOmni/ est autorisée. */
    val isStorageReady: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    /** Racine unique : toujours Download/LayaOmni/, jamais Android/data/. */
    fun downloadRoot(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "LayaOmni")

    fun rootDir(): File {
        val base = downloadRoot()
        if (isStorageReady) {
            base.mkdirs()
            listOf(
                "Chat",
                "Images",
                "Videos",
                "Audio",
                "Studio",
                "Keys",
                "Science/Recherches",
                "Science/Medical",
                "Skills",
                "Memoire",
                "Unzipped",
                "Temp",
                "System",
                "System/prompts",
                "Sandbox",
                "Sandbox/Staging"
            ).forEach { File(base, it).mkdirs() }
        }
        return base
    }

    /** Dossier sous la racine ; créé uniquement quand le stockage est prêt. */
    private fun dir(name: String): File =
        File(rootDir(), name).also { if (isStorageReady) it.mkdirs() }

    // ------------------------------------------------------------------
    // Espaces (Étape 2)
    // ------------------------------------------------------------------

    /** Espace Système : paramètres non secrets + journaux. */
    val systemDir: File get() = dir("System")

    /** Espace Sandbox : exécution isolée des compétences / workflows dynamiques. */
    val sandboxDir: File get() = dir("Sandbox")

    /** Quarantaine de la sandbox : staging avant toute activation (Étape 3). */
    val stagingDir: File get() = File(sandboxDir, "Staging").also { if (isStorageReady) it.mkdirs() }

    /** Espace Connaissances : mémoire, journal, persona. */
    val knowledgeDir: File get() = memoireDir

    /** Paramètres non secrets, JSON modifiable à chaud (aucun secret dedans). */
    val settingsJsonFile: File get() = File(systemDir, "laya_settings.json")

    /** Prompts externalisés en Markdown (modifiables à chaud). */
    val promptsDir: File get() = dir("System/prompts")

    // ------------------------------------------------------------------
    // Fichiers hérités / compatibilité
    // ------------------------------------------------------------------

    /** Fichier hérité `config_laya.txt` : lecture de migration uniquement, jamais écrit. */
    val legacyConfigTxtFile: File get() = File(rootDir(), "config_laya.txt")

    @Deprecated(
        "Ne plus écrire dans config_laya.txt : les secrets vivent dans le coffre " +
            "chiffré, les paramètres dans System/laya_settings.json. " +
            "Utiliser legacyConfigTxtFile uniquement pour la migration.",
        ReplaceWith("legacyConfigTxtFile")
    )
    val configTxtFile: File get() = legacyConfigTxtFile

    val chatDir: File get() = dir("Chat")
    val imagesDir: File get() = dir("Images")
    val videosDir: File get() = dir("Videos")
    val studioDir: File get() = dir("Studio")
    val audioDir: File get() = dir("Audio")

    /** Canal d'import UNIQUEMENT : les clés y sont chiffrées puis effacées. */
    val keysDir: File get() = dir("Keys")

    /** Alias explicite du rôle d'import du dossier Keys/. */
    val keysImportDir: File get() = keysDir

    // Extraction du module Emploi / Carrière (2026-12-09) : emploiDir,
    // candidaturesDir et suiviCsvFile sont supprimés. Le dossier
    // Download/LayaOmni/Emploi/ existant n'est pas effacé (il appartient
    // désormais à l'application Emploi séparée).
    val scienceDir: File get() = dir("Science")
    val scienceRecherchesDir: File get() = File(scienceDir, "Recherches").also { if (isStorageReady) it.mkdirs() }
    val scienceMedicalDir: File get() = File(scienceDir, "Medical").also { if (isStorageReady) it.mkdirs() }
    val skillsDir: File get() = dir("Skills")
    val memoireDir: File get() = dir("Memoire")

    /** Annuaire vivant des outils (fichier généré par le seeder, pas un asset). */
    val toolsDirectoryFile: File get() = File(memoireDir, "annuaire_outils.md")
    val unzippedDir: File get() = dir("Unzipped")

    /**
     * Persona (espace Connaissances). Le texte par défaut est externalisé
     * dans l'asset `laya/prompts/persona.md` : il est copié ici au premier
     * lancement (quand le stockage est prêt), puis modifiable librement.
     * Aucun prompt système n'est codé en dur dans le Kotlin. Sans stockage
     * prêt, le fichier est retourné tel quel, sans aucune écriture.
     */
    val personaFile: File get() = File(memoireDir, "laya_persona.md").apply {
        if (isStorageReady && !exists()) {
            runCatching {
                appContext.assets.open("laya/prompts/persona.md").use { input ->
                    outputStream().use { output -> input.copyTo(output) }
                }
            }.onFailure {
                runCatching {
                    writeText(
                        "# LayaOmni — Persona\n\n" +
                            "Modifie ce fichier pour définir l'identité et les règles de LayaOmni.\n",
                        Charsets.UTF_8
                    )
                }
            }
        } else if (isStorageReady && exists()) {
            // Nettoyage : le Corpus Carrière appartient à l'app Emploi
            // séparée — la mention disparaît de la persona existante
            // (une seule fois, sans toucher au reste du fichier).
            runCatching {
                val current = readText(Charsets.UTF_8)
                if (current.contains("Corpus Carrière")) {
                    writeText(current.replace(" et le profil utilisateur issu du Corpus Carrière", ""), Charsets.UTF_8)
                }
            }
            // Migration §9.7 : la section multimodale ajoutée à l'asset
            // doit atteindre aussi les installs existantes dont la persona
            // a déjà été copiée — on l'ajoute une seule fois, sans toucher
            // aux personnalisations de l'utilisateur.
            runCatching {
                val current = readText(Charsets.UTF_8)
                if (!current.contains("Capacités multimodales")) {
                    appContext.assets.open("laya/prompts/persona.md").use { input ->
                        val assetText = input.readBytes().toString(Charsets.UTF_8)
                        val section = assetText.substringAfter("# Capacités multimodales", "")
                        if (section.isNotBlank()) {
                            appendText("\n# Capacités multimodales$section", Charsets.UTF_8)
                        }
                    }
                } else if (!current.contains("Ne simule JAMAIS")) {
                    // Migration §9.8 : la règle anti-simulation ajoutée à
                    // la section multimodale — ligne extraite de l'asset,
                    // jamais de texte en dur ici.
                    appContext.assets.open("laya/prompts/persona.md").use { input ->
                        val assetText = input.readBytes().toString(Charsets.UTF_8)
                        val ruleLine = assetText.lines().firstOrNull { it.contains("Ne simule JAMAIS") }
                        if (!ruleLine.isNullOrBlank()) {
                            appendText("\n$ruleLine\n", Charsets.UTF_8)
                        }
                    }
                }
            }
        }
    }
    val tempDir: File get() = dir("Temp")

    /**
     * Prompts de routage sémantique (espace Système, modifiables à chaud).
     * Même mécanisme que la persona : le texte par défaut est externalisé
     * dans les assets `laya/prompts/router_local.md` (Gemma Decision) et
     * `laya/prompts/router_cloud.md` (Gemini Decision / extraction
     * d'argument), copié ici au premier lancement quand le stockage est
     * prêt, puis modifiable librement. Zéro prompt de routage en dur
     * dans le Kotlin. Sans stockage prêt, le fichier est retourné tel
     * quel, sans aucune écriture.
     */
    val routerLocalPromptFile: File get() = File(File(systemDir, "prompts"), "router_local.md").apply {
        if (isStorageReady && !exists()) {
            parentFile?.mkdirs()
            runCatching {
                appContext.assets.open("laya/prompts/router_local.md").use { input ->
                    outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }
    val routerCloudDecisionFile: File get() = File(File(systemDir, "prompts"), "router_cloud_decision.md").apply {
        if (isStorageReady && !exists()) {
            parentFile?.mkdirs()
            runCatching {
                appContext.assets.open("laya/prompts/router_cloud_decision.md").use { input ->
                    outputStream().use { output -> input.copyTo(output) }
                }
            }
        } else if (isStorageReady && exists()) {
            // Migration §9.8 : le prompt par défaut a été renforcé — les
            // installs existantes qui ont encore l'ancien défaut
            // (reconnaissable à sa ligne JSON exacte, sans le marqueur
            // §9.8) reçoivent le nouvel asset ; un prompt personnalisé
            // n'est jamais écrasé.
            runCatching {
                val current = readText(Charsets.UTF_8)
                if (!current.contains("§9.10") && (current.contains("# §9.8 — prompt renforcé") || current.contains("\"skillId\":\"<id exact de la liste ou vide>\""))) {
                    appContext.assets.open("laya/prompts/router_cloud_decision.md").use { input ->
                        outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
    }
    val routerCloudExtractFile: File get() = File(File(systemDir, "prompts"), "router_cloud_extract.md").apply {
        if (isStorageReady && !exists()) {
            parentFile?.mkdirs()
            runCatching {
                appContext.assets.open("laya/prompts/router_cloud_extract.md").use { input ->
                    outputStream().use { output -> input.copyTo(output) }
                }
            }
        } else if (isStorageReady && exists()) {
            // Migration §9.8 : même mécanisme — l'ancien prompt
            // d'extraction (choix du skill supposé connu) est remplacé
            // par le prompt de sélection + extraction ; un prompt
            // personnalisé n'est jamais écrasé.
            runCatching {
                val current = readText(Charsets.UTF_8)
                if (!current.contains("§9.8") && current.contains("{\"cleanArg\": \"...\", \"imageCount\": 1}")) {
                    appContext.assets.open("laya/prompts/router_cloud_extract.md").use { input ->
                        outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
    }
    /** Prompt d'auto-correction (boucle d'observation) : même mécanisme
     *  de copie à chaud que les prompts de routage. */
    val agentCorrectionPromptFile: File get() = File(File(systemDir, "prompts"), "agent_correction.md").apply {
        if (isStorageReady && !exists()) {
            parentFile?.mkdirs()
            runCatching {
                appContext.assets.open("laya/prompts/agent_correction.md").use { input ->
                    outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    /** Prompt de planification du chaîneur : même mécanisme. */
    val agentChainPromptFile: File get() = File(File(systemDir, "prompts"), "agent_chain.md").apply {
        if (isStorageReady && !exists()) {
            parentFile?.mkdirs()
            runCatching {
                appContext.assets.open("laya/prompts/agent_chain.md").use { input ->
                    outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    /** Prompt de commande fichier (FileVault) : même mécanisme. */
    val fileCommandPromptFile: File get() = File(File(systemDir, "prompts"), "file_command.md").apply {
        if (isStorageReady && !exists()) {
            parentFile?.mkdirs()
            runCatching {
                appContext.assets.open("laya/prompts/file_command.md").use { input ->
                    outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    /**
     * Lecture stricte du prompt de routage : d'abord le fichier
     * modifiable à chaud (`System/prompts/router_local.md`), sinon
     * l'asset livré. Zéro prompt de repli en dur dans le Kotlin : si
     * ni le fichier ni l'asset ne sont lisibles, la lecture renvoie
     * "" et l'appelant renonce à la décision (jamais de texte
     * d'instruction codé ici).
     */
    fun readRouterLocalPrompt(): String {
        val fromFile = runCatching { routerLocalPromptFile }.getOrNull()
            ?.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
        if (fromFile != null) return fromFile
        return runCatching {
            appContext.assets.open("laya/prompts/router_local.md").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
    }

    /** Même mécanisme que [readRouterLocalPrompt], pour la décision cloud. */
    fun readRouterCloudDecisionPrompt(): String {
        val fromFile = runCatching { routerCloudDecisionFile }.getOrNull()
            ?.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
        if (fromFile != null) return fromFile
        return runCatching {
            appContext.assets.open("laya/prompts/router_cloud_decision.md").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
    }

    /** Même mécanisme, pour la sélection de skill cloud (§9.8). */
    fun readRouterCloudExtractPrompt(): String {
        val fromFile = runCatching { routerCloudExtractFile }.getOrNull()
            ?.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
        if (fromFile != null) return fromFile
        return runCatching {
            appContext.assets.open("laya/prompts/router_cloud_extract.md").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
    }

    /** Même mécanisme, pour le prompt d'auto-correction de l'agent. */
    fun readAgentCorrectionPrompt(): String {
        val fromFile = runCatching { agentCorrectionPromptFile }.getOrNull()
            ?.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
        if (fromFile != null) return fromFile
        return runCatching {
            appContext.assets.open("laya/prompts/agent_correction.md").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
    }

    /** Même mécanisme, pour le prompt de planification du chaîneur. */
    fun readAgentChainPrompt(): String {
        val fromFile = runCatching { agentChainPromptFile }.getOrNull()
            ?.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
        if (fromFile != null) return fromFile
        return runCatching {
            appContext.assets.open("laya/prompts/agent_chain.md").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
    }

    /** Même mécanisme, pour le prompt de commande fichier (FileVault). */
    fun readFileCommandPrompt(): String {
        val fromFile = runCatching { fileCommandPromptFile }.getOrNull()
            ?.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
        if (fromFile != null) return fromFile
        return runCatching {
            appContext.assets.open("laya/prompts/file_command.md").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
    }

    /**
     * Helper commun de lecture stricte d'un prompt / schéma externalisé :
     * fichier modifiable à chaud (`System/prompts/<nom>`) d'abord (copié
     * depuis l'asset à la première lecture si absent), sinon l'asset
     * livré. Zéro texte de repli en dur : "" si ni le fichier ni
     * l'asset ne sont lisibles.
     */
    private fun readExternalPrompt(fileName: String): String {
        val file = File(File(systemDir, "prompts"), fileName).apply {
            if (isStorageReady && !exists()) {
                parentFile?.mkdirs()
                runCatching {
                    appContext.assets.open("laya/prompts/$fileName").use { input ->
                        outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
        val fromFile = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
        if (fromFile != null) return fromFile
        return runCatching {
            appContext.assets.open("laya/prompts/$fileName").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()?.takeIf { it.isNotBlank() }.orEmpty()
    }

    /** Schéma de décision externalisé (`System/prompts/decision_schema.json`). */
    val decisionSchemaFile: File get() = File(File(systemDir, "prompts"), "decision_schema.json").apply {
        if (isStorageReady && !exists()) {
            parentFile?.mkdirs()
            runCatching {
                appContext.assets.open("laya/prompts/decision_schema.json").use { input ->
                    outputStream().use { output -> input.copyTo(output) }
                }
            }
        } else if (isStorageReady && exists()) {
            // Refresh versionné (§10) : l'asset porte une version
            // (`"version"` en tête) ; si elle est supérieure à celle
            // de la copie, la copie est écrasée depuis l'asset — le
            // routeur relit le schéma à chaque décision, le nouveau
            // schéma est pris aussitôt. Versions égales → jamais
            // écrasé. Fichier sans version = version 0.
            runCatching {
                val assetText = appContext.assets.open("laya/prompts/decision_schema.json").use { it.readBytes().toString(Charsets.UTF_8) }
                if (schemaVersion(assetText) > schemaVersion(readText(Charsets.UTF_8))) {
                    appContext.assets.open("laya/prompts/decision_schema.json").use { input ->
                        outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
    }

    /** Version du schéma de décision (`"version"` en tête, 0 si absente ou illisible). */
    private fun schemaVersion(jsonText: String): Int =
        runCatching { JSONObject(jsonText).optInt("version", 0) }.getOrDefault(0)

    /** Lecture stricte du schéma de décision externalisé. */
    fun readDecisionSchemaJson(): String {
        // Touche le getter : semis ou refresh versionné (§10) — sans
        // cela le getter ne serait jamais lu et le refresh ne
        // s'exécuterait pas (aucun autre appelant ne le touche).
        runCatching { decisionSchemaFile }
        return readExternalPrompt("decision_schema.json")
    }

    /** Lecture stricte du prompt de traduction visuelle. */
    fun readVisualTranslatePrompt(): String = readExternalPrompt("visual_translate.md")

    /** Lecture stricte du prompt TikTok Studio. */
    fun readTikTokStudioPrompt(): String = readExternalPrompt("tiktok_studio.md")

    /** Lecture stricte du prompt de l'entonnoir de clarification. */
    fun readClarificationFunnelPrompt(): String = readExternalPrompt("clarification_funnel.md")

    /** Lecture stricte du prompt de la fabrique de skills. */
    fun readSkillFactoryPrompt(): String = readExternalPrompt("skill_factory.md")

    /** Lecture stricte du prompt de l'entonnoir Macro → Micro. */
    fun readSkillFunnelPrompt(): String = readExternalPrompt("skill_funnel.md")

    /**
     * Lecture de l'annuaire vivant des outils : fichier généré par le
     * seeder, donc PAS de repli asset. "" s'il n'existe pas encore.
     */
    fun readToolsDirectory(): String =
        runCatching { toolsDirectoryFile }.getOrNull()
            ?.takeIf { it.exists() }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            ?.takeIf { it.isNotBlank() }.orEmpty()

    // ------------------------------------------------------------------
    // Effacement sécurisé (Étape 1, correctif démarrage)
    // ------------------------------------------------------------------

    /**
     * Efface un fichier contenant un secret. CORRECTIF : plus aucun
     * `RandomAccessFile("rw")` — sur un stockage `media_rw` sans
     * `MANAGE_EXTERNAL_STORAGE`, l'ouverture en écriture pouvait lever et
     * faire crasher le démarrage. Un simple `delete()` suffit ici : le
     * fichier en clair disparaît du stockage partagé, et le secret ne
     * survit que chiffré dans le coffre Keystore.
     * Retourne true si le fichier n'existe plus après l'opération.
     */
    fun secureWipe(file: File): Boolean {
        if (!file.exists()) return true
        if (file.isDirectory) return false
        runCatching { file.delete() }
        return !file.exists()
    }

    /** Efface de façon sécurisée tous les fichiers d'un dossier (sans supprimer le dossier). */
    fun secureWipeDirectoryContents(dir: File): List<String> {
        if (!dir.exists()) return emptyList()
        return dir.listFiles()?.filter { it.isFile }?.mapNotNull { file ->
            if (secureWipe(file)) file.name else null
        }.orEmpty()
    }

    suspend inline fun <T> withEphemeralDir(block: (File) -> T): T {
        val dir = File(tempDir, UUID.randomUUID().toString()).apply { if (isStorageReady) mkdirs() }
        return try { block(dir) } finally { if (isStorageReady) dir.deleteRecursively() }
    }

    fun cleanOrphanedTempFiles() {
        if (!isStorageReady || !tempDir.exists()) return
        val uuidRx = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        tempDir.listFiles()?.forEach { entry ->
            val n = entry.name
            val isInternal = (entry.isDirectory && (n.startsWith("slot_") || uuidRx.matches(n))) ||
                (entry.isFile && (n.startsWith("note_vocale_") || n.startsWith("camera_")))
            if (isInternal) entry.deleteRecursively()
        }
    }

    fun inspectSubfolders(): List<FolderStats> {
        val root = rootDir()
        return listOf(
            "Chat", "Images", "Videos", "Audio", "Studio", "Keys",
            "Science", "Skills", "Memoire", "Unzipped", "Temp", "System", "Sandbox"
        ).map { sub ->
            val f = File(root, sub)
            val files = if (f.exists()) f.walkTopDown().filter { it.isFile }.toList() else emptyList()
            FolderStats(sub, f.absolutePath, files.size, files.sumOf { it.length() })
        }
    }

    fun totalUsedBytes(): Long {
        val root = rootDir()
        if (!root.exists()) return 0L
        return root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
