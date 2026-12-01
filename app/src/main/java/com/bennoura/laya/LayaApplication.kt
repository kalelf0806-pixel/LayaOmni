package com.bennoura.laya

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.work.WorkManager
import com.bennoura.laya.core.di.AppContainer
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class LayaApplication : Application() {
    lateinit var container: AppContainer; private set
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        container = AppContainer(this)
        // Aucune tache de fond quand l'application est fermee (0 RAM, 0 Data)
        runCatching { WorkManager.getInstance(this).cancelAllWork() }

        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            container.logger.error("CRASH", "Uncaught on ${t.name}", e)
            prevHandler?.uncaughtException(t, e)
        }
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            container.localGemma.unload(); container.voiceEngine.stopAndRelease(); container.storageGuard.cleanOrphanedTempFiles()
        }
    }
}
