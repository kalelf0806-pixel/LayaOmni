package com.bennoura.laya.core.storage

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.util.UUID

data class FolderStats(val name: String, val path: String, val fileCount: Int, val sizeBytes: Long)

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
                "Temp"
            ).forEach { File(this, it).mkdirs() }
        }
    }

    val configTxtFile: File get() = File(rootDir(), "config_laya.txt")
    val chatDir: File get() = File(rootDir(), "Chat").apply { mkdirs() }
    val imagesDir: File get() = File(rootDir(), "Images").apply { mkdirs() }
    val videosDir: File get() = File(rootDir(), "Videos").apply { mkdirs() }
    val studioDir: File get() = File(rootDir(), "Studio").apply { mkdirs() }
    val audioDir: File get() = File(rootDir(), "Audio").apply { mkdirs() }
    val keysDir: File get() = File(rootDir(), "Keys").apply { mkdirs() }
    val emploiDir: File get() = File(rootDir(), "Emploi").apply { mkdirs() }
    val candidaturesDir: File get() = File(emploiDir, "candidatures").apply { mkdirs() }
    val suiviCsvFile: File get() = File(emploiDir, "suivi_candidatures.csv")
    val scienceDir: File get() = File(rootDir(), "Science").apply { mkdirs() }
    val scienceRecherchesDir: File get() = File(scienceDir, "Recherches").apply { mkdirs() }
    val scienceMedicalDir: File get() = File(scienceDir, "Medical").apply { mkdirs() }
    val skillsDir: File get() = File(rootDir(), "Skills").apply { mkdirs() }
    val memoireDir: File get() = File(rootDir(), "Memoire").apply { mkdirs() }
    val unzippedDir: File get() = File(rootDir(), "Unzipped").apply { mkdirs() }
    val personaFile: File get() = File(memoireDir, "laya_persona.md").apply {
        if (!exists()) {
            writeText("""# Charte & Identité de LayaOmni
Tu es LayaOmni, intelligence artificielle souveraine, locale et polyvalente.
- Tu t'appuies sur la base de connaissances locale (Memoire/laya_memory_fts.db) et le profil utilisateur issu du Corpus Carrière pour savoir qui est l'utilisateur.
- Tu réponds en français avec précision, clarté et concision.
- Tu n'inventes jamais le contenu d'un fichier absent ni l'identité de l'utilisateur s'il n'est pas encore renseigné.""".trimIndent(), Charsets.UTF_8)
        }
    }
    val tempDir: File get() = File(rootDir(), "Temp").apply { mkdirs() }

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
        return listOf("Chat", "Images", "Videos", "Audio", "Studio", "Keys", "Emploi", "Science", "Skills", "Memoire", "Unzipped", "Temp").map { sub ->
            val f = File(root, sub)
            val files = f.walkTopDown().filter { it.isFile }.toList()
            FolderStats(sub, f.absolutePath, files.size, files.sumOf { it.length() })
        }
    }

    fun totalUsedBytes(): Long = rootDir().walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
