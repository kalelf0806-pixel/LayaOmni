package com.bennoura.laya.core.storage

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LayaLogger(private val storageGuard: StorageGuard) {
    private val lock = Any()
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    // Étape 2 : les journaux vivent dans l'espace Système, pas à la racine.
    val logFile: File get() = File(storageGuard.systemDir, "laya_debug.log")

    fun info(tag: String, msg: String) = write("INFO", tag, msg)

    fun error(tag: String, msg: String, t: Throwable? = null) {
        val stack = t?.let { "\n${it.javaClass.simpleName}: ${it.message}\n${it.stackTraceToString().take(900)}" }.orEmpty()
        write("ERR ", tag, "$msg$stack")
    }

    private fun write(level: String, tag: String, msg: String) {
        // Sans stockage prêt, aucun fichier n'est créé (RAM uniquement).
        if (!storageGuard.isStorageReady) return
        synchronized(lock) {
            runCatching {
                val f = logFile
                f.parentFile?.mkdirs()
                if (f.exists() && f.length() > 2_000_000L) {
                    val tail = f.readText(Charsets.UTF_8).takeLast(500_000)
                    f.writeText("[ROTATED]\n$tail\n", Charsets.UTF_8)
                }
                f.appendText("${fmt.format(Date())} [$level][$tag] $msg\n", Charsets.UTF_8)
            }
        }
    }

    fun readTail(maxChars: Int = 12_000): String = synchronized(lock) {
        runCatching {
            val f = logFile
            if (!f.exists()) "Aucun log enregistré (${f.absolutePath})." else f.readText(Charsets.UTF_8).takeLast(maxChars)
        }.getOrElse { "Erreur lecture log : ${it.message}" }
    }

    fun clear() = synchronized(lock) { runCatching { logFile.delete() } }
}
