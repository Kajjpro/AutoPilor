package com.autopilot.app.ui

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.autopilot.app.autoPilot
import com.autopilot.app.platform.AutoPilotAccessibilityService
import com.autopilot.app.platform.CaptureService
import com.autopilot.app.run.StartCheck
import com.autopilot.core.model.Workflow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Asks Android for screen capture, which always shows the system consent dialog, and reports whether it is on. */
@Composable
fun rememberCaptureRequest(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode != Activity.RESULT_OK || data == null) onResult(false)
        else {
            CaptureService.start(context, r.resultCode, data)
            scope.launch { onResult(withTimeoutOrNull(4_000) { context.autoPilot.capture.active.first { it } } == true) }
        }
    }
    return {
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        // Sharing a single app would leave the engine blind as soon as another window opens.
        launcher.launch(
            if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else manager.createScreenCaptureIntent(),
        )
    }
}

/** Starts a workflow, asking for whatever permission is still missing first. */
@Composable
fun rememberStarter(say: (String) -> Unit): (Workflow) -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val runner = context.autoPilot.runner
    var waiting by remember { mutableStateOf<Workflow?>(null) }
    var explainAccess by remember { mutableStateOf(false) }

    fun launch(w: Workflow) {
        runner.start(w)
        // With a target app the engine opens it; otherwise step aside so the workflow sees the user's screen.
        if (w.targetPackage == null) activity?.moveTaskToBack(true)
    }

    val askCapture = rememberCaptureRequest { ok ->
        val w = waiting
        waiting = null
        if (w != null) if (ok) launch(w) else say("This workflow looks for images, so it needs screen capture")
    }
    if (explainAccess) AccessibilityDialog(onDismiss = { explainAccess = false })

    return { w ->
        when (val c = runner.check(w)) {
            StartCheck.Ready -> launch(w)
            StartCheck.NeedsAccessibility -> explainAccess = true
            StartCheck.NeedsCapture -> { waiting = w; askCapture() }
            is StartCheck.Invalid -> say(c.message)
        }
    }
}

/** Explains what the access is for before sending the user to system settings. */
@Composable
fun AccessibilityDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Allow AutoPilot to tap for you") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("AutoPilot uses Android's accessibility service to read what is on the screen and to tap, swipe and type. It does this only while a workflow you started is running or while you pick an element.")
                Text("What it reads stays on this device. The app has no internet access.")
                Hint("In the next screen, open AutoPilot and turn it on. If the switch is greyed out, open App info, tap the three-dot menu and choose “Allow restricted settings”, then try again.")
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); openAccessibilitySettings(context) }) { Text("Open settings") } },
        dismissButton = {
            TextButton(onClick = { onDismiss(); openAppInfo(context) }) { Text("App info") }
            TextButton(onClick = onDismiss) { Text("Not now") }
        },
    )
}

fun openAccessibilitySettings(context: Context) {
    val me = ComponentName(context, AutoPilotAccessibilityService::class.java).flattenToString()
    // The undocumented extra highlights our entry on some devices and is ignored on the rest.
    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", me).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun openAppInfo(context: Context) = context.startActivity(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
)

fun canNotify(context: Context) = Build.VERSION.SDK_INT < 33 ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
