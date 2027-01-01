package com.autopilot.app.platform

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.autopilot.app.autoPilot
import com.autopilot.core.engine.RunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Foreground service that owns a run, so it survives the app being in the background. */
class AutomationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val runner = autoPilot.runner
        when (intent?.action) {
            ACTION_START -> begin(intent.getStringExtra(EXTRA_WORKFLOW))
            ACTION_PAUSE -> runner.pause()
            ACTION_RESUME -> runner.resume()
            else -> runner.stop()
        }
        if (job?.isActive != true) stopSelf()
        return START_NOT_STICKY
    }

    private fun begin(workflowId: String?) {
        val runner = autoPilot.runner
        // startForegroundService must always be answered with startForeground, even if there is nothing to run.
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifications.ID_RUN, Notifications.run(this, runner.status.value), type)
        if (job?.isActive == true) return
        val workflow = workflowId?.let(autoPilot.workflows::get) ?: return
        job = scope.launch {
            val updates = launch { mirrorStatus() }
            try {
                runner.execute(workflow)
            } finally {
                updates.cancel()
                // The user does not need to be told about a stop they just pressed.
                if (!runner.stoppedByUser) Notifications.result(this@AutomationService, runner.outcome)
                ServiceCompat.stopForeground(this@AutomationService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private suspend fun mirrorStatus() {
        val nm = getSystemService(NotificationManager::class.java)
        var recoveries = 0
        autoPilot.runner.status.collect { s ->
            nm.notify(Notifications.ID_RUN, Notifications.run(this, s))
            if (s.recoveries > recoveries && s.state == RunState.RECOVERING) {
                recoveries = s.recoveries
                Notifications.recovery(this, s)
            }
            delay(400) // Android drops notification updates that come faster than a few per second.
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "com.autopilot.app.START"
        const val ACTION_STOP = "com.autopilot.app.STOP"
        const val ACTION_PAUSE = "com.autopilot.app.PAUSE"
        const val ACTION_RESUME = "com.autopilot.app.RESUME"
        private const val EXTRA_WORKFLOW = "workflow"

        fun start(context: Context, workflowId: String) = ContextCompat.startForegroundService(
            context, Intent(context, AutomationService::class.java).setAction(ACTION_START).putExtra(EXTRA_WORKFLOW, workflowId),
        )
    }
}
