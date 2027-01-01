package com.autopilot.app

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.os.ParcelFileDescriptor
import com.autopilot.app.platform.AutoPilotAccessibilityService
import com.autopilot.core.detect.UiNode
import com.autopilot.core.engine.RunState
import com.autopilot.core.engine.RunStatus
import com.autopilot.core.engine.isActive
import com.autopilot.core.model.Workflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

/** Sets the phone up the way a user would and reads the screen through AutoPilot's own service. */
class Device(private val instrumentation: Instrumentation) {
    val context = instrumentation.targetContext
    val app = context.autoPilot

    fun shell(command: String) {
        // Without this flag the test framework switches off every other accessibility service, including ours.
        val ui = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).use { it.readBytes() }
    }

    suspend fun connect(): AutoPilotAccessibilityService {
        shell("pm grant com.autopilot.app android.permission.POST_NOTIFICATIONS")
        shell("settings put secure enabled_accessibility_services com.autopilot.app/com.autopilot.app.platform.AutoPilotAccessibilityService")
        shell("settings put secure accessibility_enabled 1")
        return withTimeout(20_000) { AutoPilotAccessibilityService.instance.filterNotNull().first() }
    }

    fun openApp() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        instrumentation.waitForIdleSync()
    }

    suspend fun waitFor(text: String): UiNode = withTimeout(20_000) {
        var hit: UiNode? = null
        while (hit == null) {
            hit = AutoPilotAccessibilityService.instance.value?.readWindow()?.nodes?.firstOrNull { it.label == text }
            if (hit == null) delay(200)
        }
        hit
    }

    suspend fun touch(text: String) {
        waitFor(text)
        delay(500) // Let animations finish, then look again for the final position.
        val b = waitFor(text).bounds
        AutoPilotAccessibilityService.instance.value!!.tap(b.centerX, b.centerY)
        delay(800)
    }

    fun screenshot(name: String) {
        shell("mkdir -p /sdcard/autopilot-shots")
        shell("screencap -p /sdcard/autopilot-shots/$name.png")
    }

    /** Runs a workflow to the end and returns how it ended. */
    suspend fun run(w: Workflow, during: suspend () -> Unit = {}): RunStatus {
        app.workflows.save(w)
        app.runner.start(w)
        withTimeout(10_000) { app.runner.status.first { it.workflowId == w.id && it.state.isActive } }
        during()
        return withTimeout(90_000) { app.runner.status.first { !it.state.isActive } }
    }
}

fun RunStatus.expect(state: RunState) = check(this.state == state) { "$state expected, was ${this.state}: $detail" }
