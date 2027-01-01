package com.autopilot.app

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Rect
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
        // Slow emulators report their own home screen as "not responding" and cover the app with that dialog.
        shell("settings put global hide_error_dialogs 1")
        shell("pm grant com.autopilot.app android.permission.POST_NOTIFICATIONS")
        shell("settings put secure enabled_accessibility_services com.autopilot.app/com.autopilot.app.platform.AutoPilotAccessibilityService")
        shell("settings put secure accessibility_enabled 1")
        return withTimeout(20_000) { AutoPilotAccessibilityService.instance.filterNotNull().first() }
    }

    fun openApp() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        instrumentation.waitForIdleSync()
    }

    suspend fun waitFor(text: String): UiNode {
        val deadline = System.currentTimeMillis() + 20_000
        while (true) {
            val window = AutoPilotAccessibilityService.instance.value?.readWindow()
            window?.nodes?.firstOrNull { it.label == text }?.let { return it }
            if (System.currentTimeMillis() > deadline) {
                screenshot("fail-${text.filter(Char::isLetterOrDigit)}")
                error("No “$text” in ${window?.packageName}: ${window?.nodes?.mapNotNull { it.label }}")
            }
            delay(200)
        }
    }

    suspend fun touch(text: String) {
        waitFor(text)
        delay(500) // Let animations finish, then look again for the final position.
        val b = waitFor(text).bounds
        AutoPilotAccessibilityService.instance.value!!.tap(b.centerX, b.centerY)
        delay(800)
    }

    /** Presses a button on AutoPilot's floating strip with a real touch. [waitFor] leaves that strip out on purpose. */
    suspend fun press(label: String) {
        val b = Rect()
        withTimeout(15_000) {
            while (b.isEmpty) {
                AutoPilotAccessibilityService.instance.value?.windows?.forEach { w ->
                    w.root?.findAccessibilityNodeInfosByText(label)?.firstOrNull { it.text?.toString() == label }?.getBoundsInScreen(b)
                }
                delay(200)
            }
        }
        shell("input tap ${b.centerX()} ${b.centerY()}")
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
        return withTimeout(150_000) { app.runner.status.first { !it.state.isActive } }
    }
}

fun RunStatus.expect(state: RunState) = check(this.state == state) { "$state expected, was ${this.state}: $detail" }
