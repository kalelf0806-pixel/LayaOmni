package com.bennoura.laya

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.work.*
import com.bennoura.laya.core.di.AppContainer
import com.bennoura.laya.workers.JobRadarWorker
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.util.concurrent.TimeUnit

class LayaApplication : Application() {
    lateinit var container: AppContainer; private set
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        container = AppContainer(this)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            container.logger.error("CRASH", "Uncaught on ${t.name}", e)
            prevHandler?.uncaughtException(t, e)
        }
        val req = PeriodicWorkRequestBuilder<JobRadarWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("laya_job_radar", ExistingPeriodicWorkPolicy.KEEP, req)
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            container.localGemma.unload(); container.voiceEngine.stopAndRelease(); container.storageGuard.cleanOrphanedTempFiles()
        }
    }
}
