package com.bennoura.laya

import android.app.Application
import android.content.ComponentCallbacks2
import android.app.ActivityManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.bennoura.laya.core.di.AppContainer
import com.bennoura.laya.core.storage.StorageGuard
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LayaApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val sessionLogLock = Any()

    private fun sessionLogFile(): File = StorageGuard(applicationContext).systemSessionLogFile

    /** Le fichier de session est unique et remis à zéro à chaque lancement. */
    private fun resetSessionLog() {
        runCatching {
            val file = sessionLogFile()
            file.parentFile?.mkdirs()
            FileOutputStream(file, false).use { output ->
                OutputStreamWriter(output, Charsets.UTF_8).use { writer ->
                    writer.write("LayaOmni — nouvelle session\n")
                    writer.write("Démarrage : ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())}\n")
                }
            }
        }
    }

    private fun appendSessionLog(content: String) {
        synchronized(sessionLogLock) {
            runCatching {
                val file = sessionLogFile()
                file.parentFile?.mkdirs()
                FileOutputStream(file, true).use { output ->
                    OutputStreamWriter(output, Charsets.UTF_8).use { writer ->
                        writer.write(content)
                        if (!content.endsWith("\n")) writer.write("\n")
                    }
                }
            }
        }
    }

    private fun writeSessionHeader() {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        val manager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        val root = StorageGuard(applicationContext).downloadRoot()
        val storage = runCatching { StatFs(root.absolutePath) }.getOrNull()
        val storageReady = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
        @Suppress("DEPRECATION")
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val version = packageInfo.longVersionCode.toString()
        val sqliteFiles = runCatching {
            if (root.exists()) root.walkTopDown().filter { it.isFile && it.extension.equals("db", true) }
                .map { "${it.relativeTo(root).path}: présent=${it.isFile}, lisible=${it.canRead()}, inscriptible=${it.canWrite()}, taille=${it.length()} octets" }.toList()
            else emptyList()
        }.getOrDefault(emptyList())
        val permissions = listOf(
            "MANAGE_EXTERNAL_STORAGE=${storageReady}",
            "RECORD_AUDIO=${checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED}",
            "CAMERA=${checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED}"
        ).joinToString(", ")
        appendSessionLog(
            buildString {
                appendLine("\n=== EN-TÊTE DE SESSION SYSTÈME ===")
                appendLine("Date/heure : $stamp")
                appendLine("Appareil : ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
                appendLine("Android : ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
                appendLine("Application : ${packageInfo.versionName ?: "inconnue"} (code $version)")
                appendLine("RAM : totale=${memory.totalMem / (1024 * 1024)} MiB, disponible=${memory.availMem / (1024 * 1024)} MiB, basse=${memory.lowMemory}")
                appendLine("Stockage Download/LayaOmni : prêt=$storageReady, total=${storage?.totalBytes ?: 0} octets, libre=${storage?.availableBytes ?: 0} octets")
                appendLine("Permissions : $permissions")
                appendLine("Bases SQLite détectées :")
                if (sqliteFiles.isEmpty()) appendLine("  (aucun fichier .db détecté ou accès indisponible)")
                else sqliteFiles.forEach { appendLine("  $it") }
                appendLine("=== FIN EN-TÊTE ===")
            }
        )
        val logcat = runCatching {
            val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "300"))
            val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            process.waitFor()
            output
        }.getOrElse { "logcat indisponible : ${it.javaClass.simpleName}: ${it.message}" }
        appendSessionLog("\n=== LOGCAT (buffer récent, 300 lignes) ===\n$logcat\n=== FIN LOGCAT ===")
    }

    /** Installé avant l'initialisation du conteneur pour capturer aussi les crashs précoces. */
    private fun installEarlyCrashHandler() {
        resetSessionLog()
        appendSessionLog("Handler de crash installé avant AppContainer.")
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            appendSessionLog(
                "\n=== CRASH NON ATTRAPÉ ===\n" +
                    "Date : ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())}\n" +
                    "Thread : ${thread.name}\n" +
                    "Exception : ${error.javaClass.name}: ${error.message}\n" +
                    error.stackTraceToString() +
                    "\n=== FIN CRASH ==="
            )
            runCatching {
                if (::container.isInitialized) container.logger.error("CRASH", "Uncaught on ${thread.name}", error)
            }
            prevHandler?.uncaughtException(thread, error)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Le service CPython partage le manifeste Application, mais ne doit
        // pas construire un second AppContainer dans son processus dédié.
        if (Application.getProcessName().endsWith(":python_sandbox")) return
        installEarlyCrashHandler()
        writeSessionHeader()
        runCatching { PDFBoxResourceLoader.init(applicationContext) }
        try {
            container = AppContainer(this)
        } catch (t: Throwable) {
            // Le handler installé plus haut a déjà consigné le crash dans
            appendSessionLog("\n=== ÉCHEC INITIALISATION APPCONTAINER ===\n${t.stackTraceToString()}\n=== FIN ÉCHEC ===")
            throw t
        }
        // ÉTAPE 5 — zéro tâche de fond : JobRadarWorker et WorkManager sont
        // supprimés du projet ; rien ne tourne quand l'application est fermée.
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && ::container.isInitialized) {
            runCatching {
                container.localGemma.unload()
                container.voiceEngine.stopAndRelease()
                container.storageGuard.cleanOrphanedTempFiles()
            }
        }
    }
}
