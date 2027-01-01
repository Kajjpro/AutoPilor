package com.autopilot.app

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autopilot.app.data.practiceWorkflow
import com.autopilot.app.platform.PRACTICE_PACKAGE
import com.autopilot.app.vision.BitmapFrame
import com.autopilot.app.vision.MlKitTextRecognizer
import com.autopilot.app.vision.OpenCv
import com.autopilot.core.detect.DetectionSource
import com.autopilot.core.engine.RunState
import com.autopilot.core.model.Action
import com.autopilot.core.model.Condition
import com.autopilot.core.model.Selector
import com.autopilot.core.model.Step
import com.autopilot.core.model.Workflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The real thing: real accessibility service, real gestures, real screen. Needs a device or emulator. */
@RunWith(AndroidJUnit4::class)
class PracticeRunTest {
    private val device = Device(InstrumentationRegistry.getInstrumentation())
    private val app = device.app

    @Test
    fun sampleWorkflowPlaysThePracticeScreen() = runBlocking {
        device.connect()
        device.openApp()
        val end = device.run(practiceWorkflow()) { delay(2_500); device.screenshot("09-running") }
        end.expect(RunState.COMPLETED)
        assertEquals(1, end.recoveries)
    }

    @Test
    fun emergencyStopEndsAnEndlessRun() = runBlocking {
        device.connect()
        device.openApp()
        val endless = Workflow(name = "Endless", targetPackage = PRACTICE_PACKAGE, repeatCount = 0, steps = listOf(Step(action = Action.Delay(200))))
        device.run(endless) { delay(3_000); app.runner.stop() }.expect(RunState.STOPPED)
    }

    /** Turns on screen capture through the app's own button, then finds a button by picture and by OCR. */
    @Test
    fun findsAButtonByPictureAndByReadingIt() = runBlocking {
        val service = device.connect()
        // Pre-approves the system consent dialog, which a test cannot press.
        device.shell("appops set com.autopilot.app PROJECT_MEDIA allow")
        device.openApp()
        if (!app.capture.active.value) {
            device.touch("Turn on")
            withTimeout(15_000) { app.capture.active.first { it } }
        }
        assertTrue("OpenCV did not load", OpenCv.ready)

        service.launchApp(PRACTICE_PACKAGE)
        val button = device.waitFor("Start level")
        delay(1_500)
        val shot = app.runner.readScreen()
        val frame = shot.frame as BitmapFrame
        val lines = MlKitTextRecognizer().recognize(frame)
        assertTrue("OCR read: ${lines.map { it.text }}", lines.any { it.text.contains("Start level", ignoreCase = true) })

        val b = button.bounds.scaled(frame.width / shot.width.toFloat(), frame.height / shot.height.toFloat())
        val picture = Bitmap.createBitmap(frame.bitmap, b.left, b.top, b.width, b.height)
        val saved = app.templates.add("Start", picture, minOf(frame.width, frame.height))
        val end = device.run(
            Workflow(
                name = "By picture", targetPackage = PRACTICE_PACKAGE,
                steps = listOf(Step(action = Action.Tap(Selector.Image(saved.id, saved.name)), verify = Condition.ElementVisible(Selector.Text("0 of 3 coins")))),
            ),
        )
        end.expect(RunState.COMPLETED)
        assertTrue(app.logs.live.value.any { DetectionSource.IMAGE.label in it.message })
    }

    /** Opens every main screen once and keeps a picture of each. */
    @Test
    fun screensOpen() = runBlocking {
        device.connect()
        device.openApp()
        device.touch("Run"); device.screenshot("01-run")
        device.touch("Workflows"); device.screenshot("02-workflows")
        device.touch("Practice run"); device.screenshot("03-editor")
        device.touch("Tap “Start level”"); device.screenshot("04-step")
        device.touch("Back to workflow")
        device.touch("Back")
        device.touch("Logs"); device.screenshot("05-logs")
        device.touch("Settings"); device.screenshot("06-settings")
        device.touch("Workflows")
        device.touch("New workflow"); device.screenshot("07-new")
        device.touch("Add step"); device.screenshot("08-add-step")
    }
}
