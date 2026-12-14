package com.example.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.PulseQueueApp
import kotlinx.coroutines.flow.first

class AutomationWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? PulseQueueApp ?: return Result.success()
        val shouldRun = app.container.configRepository.serviceShouldRunFlow.first()
        if (shouldRun && !app.container.automationEngine.isRunning()) {
            AutomationService.startService(applicationContext)
        }
        return Result.success()
    }
}
