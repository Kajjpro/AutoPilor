package com.autopilot.app.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.autopilot.app.MainActivity
import com.autopilot.app.R
import com.autopilot.core.engine.RunState
import com.autopilot.core.engine.RunStatus

object Notifications {
    const val ID_RUN = 1
    const val ID_CAPTURE = 2
    private const val ID_RESULT = 3
    private const val ID_RECOVERY = 4
    private const val CHANNEL_STATUS = "status"
    private const val CHANNEL_ALERTS = "alerts"

    fun createChannels(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_STATUS, "Running workflow", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Progress and the Stop button while a workflow runs"
                },
                NotificationChannel(CHANNEL_ALERTS, "Errors and recovery", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "When a workflow fails, stops safely, or recovers from something unexpected"
                },
            ),
        )
    }

    private fun base(context: Context, channel: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(0xFFFFB547.toInt())
        .setContentIntent(
            PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
            ),
        )

    fun run(context: Context, s: RunStatus): Notification {
        val paused = s.state == RunState.PAUSED
        return base(context, CHANNEL_STATUS)
            .setContentTitle(s.workflowName.ifBlank { "Starting" })
            .setContentText(
                when {
                    s.detail.isNotBlank() -> s.detail
                    s.stepTitle.isNotBlank() -> s.stepTitle
                    else -> "Getting ready"
                },
            )
            .setSubText("${s.completedActions} done")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop", service(context, AutomationService.ACTION_STOP))
            .addAction(0, if (paused) "Resume" else "Pause", service(context, if (paused) AutomationService.ACTION_RESUME else AutomationService.ACTION_PAUSE))
            .build()
    }

    fun capture(context: Context): Notification = base(context, CHANNEL_STATUS)
        .setContentTitle("Screen capture is on")
        .setContentText("Used to recognize images and text. Nothing is saved or sent.")
        .setOngoing(true)
        .addAction(
            0, "Turn off",
            PendingIntent.getService(
                context, 1, Intent(context, CaptureService::class.java).setAction(CaptureService.ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    /** Tells the user how a run ended, unless they stopped it themselves. */
    fun result(context: Context, s: RunStatus) {
        val title = when (s.state) {
            RunState.COMPLETED -> "${s.workflowName} finished"
            RunState.FAILED -> "${s.workflowName} failed"
            else -> "${s.workflowName} stopped"
        }
        post(context, ID_RESULT, base(context, CHANNEL_ALERTS).setContentTitle(title).setContentText(s.detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(s.detail)).setAutoCancel(true).build())
    }

    fun recovery(context: Context, s: RunStatus) = post(
        context, ID_RECOVERY,
        base(context, CHANNEL_ALERTS).setContentTitle("${s.workflowName} is recovering")
            .setContentText(s.detail.ifBlank { "Something unexpected appeared" }).setOnlyAlertOnce(true).setAutoCancel(true).setTimeoutAfter(15_000).build(),
    )

    private fun post(context: Context, id: Int, n: Notification) {
        // Posting without the permission is silently ignored by Android, which is what we want.
        context.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    private fun service(context: Context, action: String): PendingIntent = PendingIntent.getService(
        context, action.hashCode(), Intent(context, AutomationService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )
}
