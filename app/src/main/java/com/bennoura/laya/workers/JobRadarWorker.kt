package com.bennoura.laya.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.bennoura.laya.LayaApplication

class JobRadarWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as LayaApplication
        return runCatching { app.container.jobRadarEngine.scanAndStore(); Result.success() }.getOrElse { Result.retry() }
    }
}
