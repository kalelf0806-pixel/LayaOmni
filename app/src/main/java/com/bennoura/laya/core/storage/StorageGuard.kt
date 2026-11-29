package com.bennoura.laya.core.storage

import android.content.Context
import java.io.File
import java.util.UUID

class StorageGuard(context: Context) {
    private val appContext = context.applicationContext
    val workRoot: File = File(appContext.cacheDir, "work").apply { mkdirs() }
    val applicationsDir: File = File(appContext.filesDir, "applications").apply { mkdirs() }
    val scienceExportsDir: File = File(appContext.filesDir, "science_exports").apply { mkdirs() }

    suspend inline fun <T> withEphemeralDir(block: (File) -> T): T {
        val dir = File(workRoot, UUID.randomUUID().toString()).apply { mkdirs() }
        return try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    fun cleanOrphanedTempFiles() {
        workRoot.listFiles()?.forEach { it.deleteRecursively() }
        val cutoff = System.currentTimeMillis() - 86_400_000L
        File(appContext.cacheDir, "share").listFiles()?.forEach {
            if (it.lastModified() < cutoff) it.deleteRecursively()
        }
    }

    fun deleteApplicationArtifacts(uid: String) {
        File(applicationsDir, uid).deleteRecursively()
    }

    fun totalUsedBytes(): Long =
        folderSize(applicationsDir) + folderSize(scienceExportsDir) + folderSize(appContext.cacheDir)

    private fun folderSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
