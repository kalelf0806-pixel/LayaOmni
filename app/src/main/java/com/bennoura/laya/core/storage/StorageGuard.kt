package com.bennoura.laya.core.storage

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.util.UUID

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
                "Emploi/candidatures",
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

    val emploiDir: File get() = dir("Emploi")
    val candidaturesDir: File get() = File(emploiDir, "candidatures").also { if (isStorageReady) it.mkdirs() }
    val suiviCsvFile: File get() = File(emploiDir, "suivi_candidatures.csv")
    val scienceDir: File get() = dir("Science")
    val scienceRecherchesDir: File get() = File(scienceDir, "Recherches").also { if (isStorageReady) it.mkdirs() }
    val scienceMedicalDir: File get() = File(scienceDir, "Medical").also { if (isStorageReady) it.mkdirs() }
    val skillsDir: File get() = dir("Skills")
    val memoireDir: File get() = dir("Memoire")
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
        }
    }
    val tempDir: File get() = dir("Temp")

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
        if (!isStorageReady) return
        tempDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    fun deleteApplicationArtifacts(uid: String) {
        if (!isStorageReady) return
        File(candidaturesDir, uid).deleteRecursively()
        val shortId = uid.take(6)
        candidaturesDir.listFiles()?.filter { it.name.endsWith("_$shortId") }?.forEach { it.deleteRecursively() }
        File(appContext.filesDir, "applications/$uid").deleteRecursively()
    }

    fun inspectSubfolders(): List<FolderStats> {
        val root = rootDir()
        return listOf(
            "Chat", "Images", "Videos", "Audio", "Studio", "Keys", "Emploi",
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
