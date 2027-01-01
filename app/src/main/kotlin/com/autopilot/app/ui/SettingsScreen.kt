package com.autopilot.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autopilot.app.autoPilot
import com.autopilot.app.platform.AutoPilotAccessibilityService
import com.autopilot.app.platform.CaptureService
import com.autopilot.app.vision.OpenCv

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val app = context.autoPilot
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val service by AutoPilotAccessibilityService.instance.collectAsStateWithLifecycle()
    val capturing by app.capture.active.collectAsStateWithLifecycle()
    val askCapture = rememberCaptureRequest { }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        Panel {
            SectionTitle("Stopping a run")
            SwitchRow("Volume down stops everything", "Works over any app while a workflow is running.", settings.volumeStops) { v ->
                app.settings.update { it.copy(volumeStops = v) }
            }
            Hint("You can also use Stop in the floating controls or in the notification.")
        }
        Panel {
            SectionTitle("Access")
            StateRow("Accessibility", if (service != null) "On" else "Off", service != null, "Open settings") { openAccessibilitySettings(context) }
            StateRow("Screen capture", if (capturing) "On" else "Off", capturing, if (capturing) "Turn off" else "Turn on") {
                if (capturing) CaptureService.stop(context) else askCapture()
            }
            StateRow("Image matching (OpenCV)", if (OpenCv.ready) "Available" else "Not available on this device", OpenCv.ready, null) { }
        }
        Panel {
            SectionTitle("Safety limits that are always on")
            Hint("AutoPilot stops at permission prompts, app installs, Play Store purchases and the lock screen. It never types into password fields, and it waits while you are on a call or using this app.")
        }
        Panel {
            SectionTitle("Before you automate someone else's app")
            Hint("Some apps and games forbid automation in their terms and may suspend accounts for it. Check the rules of the app you target.")
        }
    }
}

@Composable
private fun StateRow(title: String, state: String, good: Boolean, action: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Hint(state, color = if (good) Cockpit.Green else Cockpit.InkDim)
        }
        if (action != null) TextButton(onClick = onClick) { Text(action) }
    }
}
