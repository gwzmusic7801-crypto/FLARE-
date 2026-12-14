package com.example.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.PulseQueueApp
import com.example.engine.EngineState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class AutomationService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannel(this)
        val app = application as PulseQueueApp
        val engine = app.container.automationEngine

        engine.setAlertHandler { title, message, openBrowser, openApi ->
            NotificationHelper.showAlertNotification(
                context = this,
                title = title,
                message = message,
                openBrowser = openBrowser,
                openApiConfig = openApi,
            )
        }

        val initialConfig = app.container.configRepository.configState.value
        val initialNotification = NotificationHelper.buildForegroundNotification(
            context = this,
            state = engine.state.value,
            followingCount = initialConfig.igFollowingCount,
            threshold = initialConfig.followThreshold,
            tokenMissingOrInvalid = initialConfig.prApiToken.isBlank() || engine.tokenInvalidFlag.value,
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NotificationHelper.NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NotificationHelper.NOTIFICATION_ID, initialNotification)
        }

        observerJob = serviceScope.launch {
            combine(
                engine.state,
                app.container.configRepository.configState,
                engine.tokenInvalidFlag,
            ) { state, config, tokenInvalid ->
                Triple(state, config, tokenInvalid)
            }.collect { (state, config, tokenInvalid) ->
                val missingOrInvalid = config.prApiToken.isBlank() || tokenInvalid
                NotificationHelper.updateForegroundNotification(
                    context = this@AutomationService,
                    state = state,
                    followingCount = config.igFollowingCount,
                    threshold = config.followThreshold,
                    tokenMissingOrInvalid = missingOrInvalid,
                )
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as PulseQueueApp
        val engine = app.container.automationEngine

        when (intent?.action) {
            NotificationHelper.ACTION_PAUSE -> {
                engine.pause("Paused from notification")
            }
            NotificationHelper.ACTION_RESUME -> {
                engine.resume()
            }
            NotificationHelper.ACTION_STOP -> {
                serviceScope.launch(Dispatchers.IO) {
                    app.container.configRepository.setServiceShouldRun(false)
                }
                engine.stop()
                WorkManager.getInstance(this).cancelUniqueWork(WORK_NAME)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                serviceScope.launch(Dispatchers.IO) {
                    app.container.configRepository.setServiceShouldRun(true)
                }
                scheduleWatchdog(this)
                engine.start()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        observerJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val WORK_NAME = "pulsequeue_watchdog"

        fun startService(context: Context) {
            val intent = Intent(context, AutomationService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun pauseService(context: Context) {
            val intent = Intent(context, AutomationService::class.java).apply {
                action = NotificationHelper.ACTION_PAUSE
            }
            context.startService(intent)
        }

        fun resumeService(context: Context) {
            val intent = Intent(context, AutomationService::class.java).apply {
                action = NotificationHelper.ACTION_RESUME
            }
            context.startService(intent)
        }

        fun stopService(context: Context) {
            val intent = Intent(context, AutomationService::class.java).apply {
                action = NotificationHelper.ACTION_STOP
            }
            context.startService(intent)
        }

        private fun scheduleWatchdog(context: Context) {
            val request = PeriodicWorkRequestBuilder<AutomationWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
