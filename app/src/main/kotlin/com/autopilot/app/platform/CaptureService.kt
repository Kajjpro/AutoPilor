package com.autopilot.app.platform

import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.autopilot.app.autoPilot

/** Keeps the user-approved screen capture alive and shows that it is on. */
class CaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val capture = autoPilot.capture
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        if (intent?.action == ACTION_STOP || data == null) {
            capture.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        // Android 14 requires the foreground service to be running before the projection is created.
        ServiceCompat.startForeground(
            this, Notifications.ID_CAPTURE, Notifications.capture(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
        val projection = runCatching {
            getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED), data)
        }.onFailure { Log.w("AutoPilot", "Screen capture was refused", it) }.getOrNull()
        if (projection == null) stopSelf() else capture.start(projection, onEnded = ::stopSelf)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        autoPilot.capture.stop()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.autopilot.app.CAPTURE_STOP"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"

        fun start(context: Context, resultCode: Int, data: Intent) = ContextCompat.startForegroundService(
            context, Intent(context, CaptureService::class.java).putExtra(EXTRA_CODE, resultCode).putExtra(EXTRA_DATA, data),
        )

        fun stop(context: Context) { context.stopService(Intent(context, CaptureService::class.java)) }
    }
}
