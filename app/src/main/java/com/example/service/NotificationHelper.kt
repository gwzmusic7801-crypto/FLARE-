package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.example.R
import com.example.engine.EngineState
import com.example.ui.BrowserActivity
import com.example.ui.MainActivity

object NotificationHelper {
    const val CHANNEL_ID = "automation"
    const val NOTIFICATION_ID = 1001
    const val ALERT_NOTIFICATION_ID = 1002

    const val ACTION_PAUSE = "com.example.action.PAUSE"
    const val ACTION_RESUME = "com.example.action.RESUME"
    const val ACTION_STOP = "com.example.action.STOP"

    const val EXTRA_OPEN_API_CONFIG = "extra_open_api_config"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun buildForegroundNotification(
        context: Context,
        state: EngineState,
        followingCount: Int,
        threshold: Int,
        tokenMissingOrInvalid: Boolean,
    ): Notification {
        ensureChannel(context)

        val openApiSheet = tokenMissingOrInvalid ||
            (state is EngineState.Paused && state.requiresApiConfig)

        val contentIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_API_CONFIG, openApiSheet)
        }
        val contentPending = PendingIntent.getActivity(
            context,
            if (openApiSheet) 101 else 100,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title: String
        val body: String
        when {
            openApiSheet -> {
                title = "PulseQueue · Action needed"
                body = context.getString(R.string.notification_missing_token)
            }
            state is EngineState.Following -> {
                title = "Following @${state.current}"
                body = "Following $followingCount / $threshold"
            }
            state is EngineState.WaitingForUnfollow -> {
                title = "Threshold reached ($followingCount / $threshold)"
                body = "Preparing self-followed unfollow batch"
            }
            state is EngineState.Unfollowing -> {
                title = "Unfollowing @${state.current}"
                body = "${state.remaining} remaining · $followingCount / $threshold"
            }
            state is EngineState.Throttled -> {
                val mins = (state.retryAfterMs / 60_000L).coerceAtLeast(1L)
                title = "Throttled — backing off"
                body = "Resuming in ~${mins}m · $followingCount / $threshold"
            }
            state is EngineState.Paused -> {
                title = "Paused"
                body = "${state.reason} · $followingCount / $threshold"
            }
            state is EngineState.Stopped -> {
                title = "Stopped"
                body = "Following $followingCount / $threshold"
            }
            else -> {
                title = "PulseQueue Active"
                body = "Idle · Following $followingCount / $threshold"
            }
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (state is EngineState.Paused) {
            val resumeIntent = Intent(context, AutomationService::class.java).apply { action = ACTION_RESUME }
            val resumePending = PendingIntent.getService(
                context,
                201,
                resumeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, context.getString(R.string.notification_action_resume), resumePending)
        } else {
            val pauseIntent = Intent(context, AutomationService::class.java).apply { action = ACTION_PAUSE }
            val pausePending = PendingIntent.getService(
                context,
                202,
                pauseIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, context.getString(R.string.notification_action_pause), pausePending)
        }

        val stopIntent = Intent(context, AutomationService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            context,
            203,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        builder.addAction(0, context.getString(R.string.notification_action_stop), stopPending)

        return builder.build()
    }

    fun showAlertNotification(
        context: Context,
        title: String,
        message: String,
        openBrowser: Boolean = false,
        openApiConfig: Boolean = false,
    ) {
        ensureChannel(context)
        val intent = if (openBrowser) {
            Intent(context, BrowserActivity::class.java)
        } else {
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_API_CONFIG, openApiConfig)
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            301,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(ALERT_NOTIFICATION_ID, notification)
    }

    fun updateForegroundNotification(
        context: Context,
        state: EngineState,
        followingCount: Int,
        threshold: Int,
        tokenMissingOrInvalid: Boolean,
    ) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(
            NOTIFICATION_ID,
            buildForegroundNotification(context, state, followingCount, threshold, tokenMissingOrInvalid),
        )
    }
}
