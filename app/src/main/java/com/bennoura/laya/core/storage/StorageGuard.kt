package com.bennoura.laya.core.storage

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

data class FolderStats(val name: String, val path: String, val fileCount: Int, val sizeBytes: Long)

/**
 * ÉTAPE 2 — Séparation stricte des espaces de stockage.
 *
 * Trois espaces, trois rôles, aucun mélange :
 *
 * - SYSTÈME   : `LayaOmni/System/` — paramètres non secrets
 *   (`laya_settings.json`, `prompts/`) et journaux (`laya_debug.log`).
 *   Modifiable à chaud par l'utilisateur, ne contient JAMAIS de secret.
 * - SANDBOX   : `LayaOmni/Sandbox/` — zone isolée d'exécution des
 *   compétences / workflows générés dynamiquement. `Sandbox/Staging/` est
 *   la zone de quarantaine : rien n'y est exécuté en production sans
 *   validation (voir Étape 3, DynamicSkillFactory).
 * - CONNAISSANCES : `LayaOmni/Memoire/` — base de connaissances, journal
 *   de mémoire et persona. Jamais mélangé à la sandbox ni au système.
 *
 * Le reste de l'espace utilisateur historique (Chat, Images, Videos, Audio,
 * Studio, Emploi, Science, Unzipped, Temp) est conservé tel quel pour ne
 * casser aucune fonctionnalité existante.
 *
 * - `Keys/` est un canal d'IMPORT UNIQUEMENT : on y dépose une clé en clair,
 *   [com.bennoura.laya.core.security.SecretVault] la chiffre dans le
 *   Keystore puis l'efface de façon sécurisée. Il ne faut jamais lire une
 *   clé en clair depuis ce dossier à l'exécution.
 * - `config_laya.txt` est un fichier HÉRITÉ : il n'est plus jamais écrit,
 *   il est lu une seule fois pour migration puis effacé de façon sécurisée.
 */
class StorageGuard(context: Context) {
    private val appContext = context.applicationContext

    fun rootDir(): File {
        val canWritePublic = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
        val base = if (canWritePublic) {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "LayaOmni")
        } else {
            File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "LayaOmni")
        }
        return base.apply {
            mkdirs()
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
            ).forEach { File(this, it).mkdirs() }
        }
    }

    // ------------------------------------------------------------------
    // Espaces (Étape 2)
    // ------------------------------------------------------------------

    /** Espace Système : paramètres non secrets + journaux. */
    val systemDir: File get() = File(rootDir(), "System").apply { mkdirs() }

    /** Espace Sandbox : exécution isolée des compétences / workflows dynamiques. */
    val sandboxDir: File get() = File(rootDir(), "Sandbox").apply { mkdirs() }

    /** Quarantaine de la sandbox : staging avant toute activation. */
    val stagingDir: File get() = File(sandboxDir, "Staging").apply { mkdirs() }

    /** Espace Connaissances : mémoire, journal, persona. */
    val knowledgeDir: File get() = memoireDir

    /** Paramètres non secrets, JSON modifiable à chaud (aucun secret dedans). */
    val settingsJsonFile: File get() = File(systemDir, "laya_settings.json")

    /** Prompts externalisés en Markdown (modifiables à chaud). */
    val promptsDir: File get() = File(systemDir, "prompts").apply { mkdirs() }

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

    val chatDir: File get() = File(rootDir(), "Chat").apply { mkdirs() }
    val imagesDir: File get() = File(rootDir(), "Images").apply { mkdirs() }
    val videosDir: File get() = File(rootDir(), "Videos").apply { mkdirs() }
    val studioDir: File get() = File(rootDir(), "Studio").apply { mkdirs() }
    val audioDir: File get() = File(rootDir(), "Audio").apply { mkdirs() }

    /** Canal d'import UNIQUEMENT : les clés y sont chiffrées puis effacées. */
    val keysDir: File get() = File(rootDir(), "Keys").apply { mkdirs() }

    /** Alias explicite du rôle d'import du dossier Keys/. */
    val keysImportDir: File get() = keysDir

    val emploiDir: File get() = File(rootDir(), "Emploi").apply { mkdirs() }
    val candidaturesDir: File get() = File(emploiDir, "candidatures").apply { mkdirs() }
    val suiviCsvFile: File get() = File(emploiDir, "suivi_candidatures.csv")
    val scienceDir: File get() = File(rootDir(), "Science").apply { mkdirs() }
    val scienceRecherchesDir: File get() = File(scienceDir, "Recherches").apply { mkdirs() }
    val scienceMedicalDir: File get() = File(scienceDir, "Medical").apply { mkdirs() }
    val skillsDir: File get() = File(rootDir(), "Skills").apply { mkdirs() }
    val memoireDir: File get() = File(rootDir(), "Memoire").apply { mkdirs() }
    val unzippedDir: File get() = File(rootDir(), "Unzipped").apply { mkdirs() }

    /**
     * Persona (espace Connaissances). Le texte par défaut est externalisé
     * dans l'asset `laya/prompts/persona.md` : il est copié ici au premier
     * lancement, puis modifiable librement par l'utilisateur. Aucun prompt
     * système n'est codé en dur dans le Kotlin.
     */
    val personaFile: File get() = File(memoireDir, "laya_persona.md").apply {
        if (!exists()) {
            runCatching {
                appContext.assets.open("laya/prompts/persona.md").use { input ->
                    outputStream().use { output -> input.copyTo(output) }
                }
            }.onFailure {
                writeText(
                    "# LayaOmni — Persona\n\n" +
                        "Modifie ce fichier pour définir l'identité et les règles de LayaOmni.\n",
                    Charsets.UTF_8
                )
            }
        }
    }
    val tempDir: File get() = File(rootDir(), "Temp").apply { mkdirs() }

    // ------------------------------------------------------------------
    // Effacement sécurisé (Étape 1)
    // ------------------------------------------------------------------

    /**
     * Efface un fichier contenant un secret : écrase son contenu avec des
     * zéros (meilleur effort, le stockage flash ne garantit pas
     * l'écrasement physique) puis supprime le fichier.
     * Retourne true si le fichier n'existe plus après l'opération.
     */
    fun secureWipe(file: File): Boolean {
        if (!file.exists()) return true
        runCatching {
            if (file.isFile) {
                RandomAccessFile(file, "rw").use { raf ->
                    val zeros = ByteArray(8192)
                    var remaining = raf.length()
                    raf.seek(0)
                    while (remaining > 0) {
                        val chunk = minOf(remaining, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, chunk)
                        remaining -= chunk
                    }
                    raf.channel.force(true)
                }
            }
        }
        return runCatching { file.delete() }.getOrDefault(false) && !file.exists()
    }

    /** Efface de façon sécurisée tous les fichiers d'un dossier (sans supprimer le dossier). */
    fun secureWipeDirectoryContents(dir: File): List<String> {
        if (!dir.exists()) return emptyList()
        return dir.listFiles()?.filter { it.isFile }?.mapNotNull { file ->
            if (secureWipe(file)) file.name else null
        }.orEmpty()
    }

    suspend inline fun <T> withEphemeralDir(block: (File) -> T): T {
        val dir = File(tempDir, UUID.randomUUID().toString()).apply { mkdirs() }
        return try { block(dir) } finally { dir.deleteRecursively() }
    }

    fun cleanOrphanedTempFiles() {
        tempDir.listFiles()?.forEach { it.deleteRecursively() }
        appContext.cacheDir.listFiles()?.filter { it.name == "work" || it.name == "share" }?.forEach { it.deleteRecursively() }
    }

    fun deleteApplicationArtifacts(uid: String) {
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
            val files = f.walkTopDown().filter { it.isFile }.toList()
            FolderStats(sub, f.absolutePath, files.size, files.sumOf { it.length() })
        }
    }

    fun totalUsedBytes(): Long = rootDir().walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
