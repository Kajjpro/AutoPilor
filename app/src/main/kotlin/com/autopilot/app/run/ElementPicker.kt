package com.autopilot.app.run

import com.autopilot.app.platform.AutoPilotAccessibilityService
import com.autopilot.app.platform.ControlOverlay
import com.autopilot.core.detect.ScreenSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Lets the user point at an element instead of describing it: AutoPilot steps back, the user opens the right screen
 * and presses Capture, and the editor then shows that screen with every element selectable.
 */
class ElementPicker(private val scope: CoroutineScope, private val runner: RunController) {
    private val _captured = MutableStateFlow<ScreenSnapshot?>(null)
    val captured: StateFlow<ScreenSnapshot?> = _captured.asStateFlow()

    /** Returns false when accessibility access is off. Call on the main thread. */
    fun begin(launchPackage: String?): Boolean {
        val svc = AutoPilotAccessibilityService.instance.value ?: return false
        _captured.value = null
        svc.overlay.show(
            "Open the screen",
            listOf(
                ControlOverlay.Button("Capture", 0xFFFFB547.toInt()) { capture() },
                ControlOverlay.Button("Cancel", 0xFFA9B4BC.toInt()) { svc.overlay.hide(); svc.openAutoPilot() },
            ),
        )
        scope.launch { if (launchPackage != null) svc.launchApp(launchPackage) }
        return true
    }

    private fun capture() {
        val svc = AutoPilotAccessibilityService.instance.value ?: return
        scope.launch {
            svc.overlay.hide()
            delay(350) // Give the capture a frame without our controls in it.
            _captured.value = runCatching { runner.readScreen() }.getOrNull()
            svc.openAutoPilot()
        }
    }

    fun clear() { _captured.value = null }
}
