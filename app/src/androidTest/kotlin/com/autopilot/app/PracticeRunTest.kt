package com.autopilot.app

import android.app.UiAutomation
import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autopilot.app.data.practiceWorkflow
import com.autopilot.app.platform.AutoPilotAccessibilityService
import com.autopilot.core.engine.RunState
import com.autopilot.core.engine.isActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The real thing: real accessibility service, real gestures, real screen. Needs a device or emulator. */
@RunWith(AndroidJUnit4::class)
class PracticeRunTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun shell(command: String) {
        // Without this flag the test framework switches off every other accessibility service, including ours.
        val ui = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).use { it.readBytes() }
    }

    @Test
    fun sampleWorkflowPlaysThePracticeScreen() = runBlocking {
        shell("settings put secure enabled_accessibility_services com.autopilot.app/com.autopilot.app.platform.AutoPilotAccessibilityService")
        shell("settings put secure accessibility_enabled 1")
        withTimeout(20_000) { AutoPilotAccessibilityService.instance.filterNotNull().first() }

        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        instrumentation.waitForIdleSync()
        val app = context.autoPilot
        val workflow = practiceWorkflow()
        app.workflows.save(workflow)
        app.runner.start(workflow)

        withTimeout(10_000) { app.runner.status.first { it.state.isActive } }
        val end = withTimeout(90_000) { app.runner.status.first { !it.state.isActive } }
        assertEquals(end.detail, RunState.COMPLETED, end.state)
        assertEquals(1, end.recoveries)
    }
}
