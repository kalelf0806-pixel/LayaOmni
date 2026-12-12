package com.bennoura.laya

import android.app.Application
import android.content.ComponentCallbacks2
import com.bennoura.laya.core.di.AppContainer
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LayaApplication : Application() {
    lateinit var container: AppContainer
        private set

    /**
     * CORRECTIF DÉMARRAGE : le handler de crash est installé TOUT EN HAUT
     * de `onCreate()`, AVANT `PDFBoxResourceLoader` et AVANT `AppContainer`.
     * Toute exception synchrone dans le conteneur est donc capturée et
     * consignée, au lieu de tuer l'application sans aucune trace
     * (c'était le cas avant : `laya_debug.log` n'existait même pas).
     *
     * Repli : `filesDir/crash_boot.txt` — c'est la seule écriture autorisée
     * dans le stockage privé de l'application, et uniquement en cas de
     * crash précoce, quand le journal normal (`Download/LayaOmni/System/`)
     * n'est pas encore accessible.
     */
    private fun installEarlyCrashHandler() {
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { writeCrashBoot(t, e) }
            runCatching {
                if (::container.isInitialized) container.logger.error("CRASH", "Uncaught on ${t.name}", e)
            }
            prevHandler?.uncaughtException(t, e)
        }
    }

    private fun writeCrashBoot(t: Thread, e: Throwable) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val f = File(filesDir, "crash_boot.txt")
        runCatching {
            f.parentFile?.mkdirs()
            val prev = if (f.exists()) f.readText(Charsets.UTF_8).takeLast(20_000) else ""
            f.writeText(
                prev + "\n[$stamp] BOOT CRASH on ${t.name}: ${e.javaClass.name}: ${e.message}\n" +
                    e.stackTraceToString().take(8_000) + "\n",
                Charsets.UTF_8
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Le service CPython partage le manifeste Application, mais ne doit
        // pas construire un second AppContainer dans son processus dédié.
        if (Application.getProcessName().endsWith(":python_sandbox")) return
        installEarlyCrashHandler()
        runCatching { PDFBoxResourceLoader.init(applicationContext) }
        try {
            container = AppContainer(this)
        } catch (t: Throwable) {
            // Le handler installé plus haut a déjà consigné le crash dans
            // filesDir/crash_boot.txt ; on laisse Android appliquer son
            // comportement par défaut (l'application s'arrête, mais avec
            // une trace exploitable au lieu d'un écran noir muet).
            runCatching { writeCrashBoot(Thread.currentThread(), t) }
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
