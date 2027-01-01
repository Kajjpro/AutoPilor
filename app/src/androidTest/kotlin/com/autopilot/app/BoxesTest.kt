package com.autopilot.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autopilot.app.platform.AutoPilotAccessibilityService
import com.autopilot.core.engine.RunState
import com.autopilot.core.model.Action
import com.autopilot.core.model.Bounds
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

private const val BOXES = "com.autopilot.app.test"

/** Sixteen boxes with different shapes: pick the symbol the way a user does, then let a run open every box that has it. */
@RunWith(AndroidJUnit4::class)
class BoxesTest {
    private val device = Device(InstrumentationRegistry.getInstrumentation())
    private val app = device.app

    private suspend fun nodes() = AutoPilotAccessibilityService.instance.value!!.readWindow().nodes
    private suspend fun waitForScore(round: Int) = device.waitFor("Round $round: opened 0, wrong 0")
    private suspend fun score() = nodes().firstNotNullOf { n -> n.label?.takeIf { it.startsWith("Round ") } }

    private fun deal(round: Int) = device.context.startActivity(
        Intent().setClassName(BOXES, "com.autopilot.boxes.BoxesActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("round", round),
    )

    /** The middle of a box on the board, as a share of the screen. Mirrors how BoxesActivity lays them out. */
    private fun center(board: Bounds, i: Int): Pair<Float, Float> {
        val cell = board.width / 4.4f
        return board.left + cell * (0.2f + i % 4 + 0.5f) to board.top + board.height * 0.5f - cell * 1.6f + (i / 4 + 0.5f) * cell
    }

    /** Two fingers, one above the other, moving apart. */
    private suspend fun AccessibilityService.pinch(x: Int, y: Int, from: Int, to: Int) {
        fun finger(side: Int) = GestureDescription.StrokeDescription(
            Path().apply { moveTo(x.toFloat(), (y + side * from).toFloat()); lineTo(x.toFloat(), (y + side * to).toFloat()) }, 0, 600,
        )
        dispatchGesture(GestureDescription.Builder().addStroke(finger(-1)).addStroke(finger(1)).build(), null, null)
        delay(1_500)
    }

    @Test
    fun opensEveryBoxWithTheSameSymbolWhateverItsShape() = runBlocking {
        val service = device.connect()
        device.shell("appops set com.autopilot.app PROJECT_MEDIA allow")
        device.openApp()
        val tap = Step(action = Action.Tap(Selector.Image("")), verify = Condition.ScreenChanged())
        val w = Workflow(name = "Open boxes", targetPackage = BOXES, steps = listOf(tap))
        app.workflows.save(w)

        // Pick: editor, Pick on screen, Capture, frame the symbol, Use this.
        device.touch("Workflows")
        device.touch("Open boxes")
        device.touch("Tap image “unnamed”")
        device.touch("Pick on screen")
        withTimeout(15_000) { app.capture.active.first { it } }
        waitForScore(1)
        delay(1_500)
        device.press("Capture")
        device.touch("Image")
        val picture = device.waitFor("Captured screen").bounds
        // Box 0 is an ordinary one in round 1: the other symbols are on 5, 8, 12 and 15.
        val screen = app.picker.captured.value!!
        val board = screen.nodes.first { it.label == "Board" }.bounds
        val k = picture.width / screen.width.toFloat()
        val (cx, cy) = center(board, 0)
        val half = board.width / 4.4f * 0.27f
        fun x(v: Float) = (picture.left + v * k).toInt()
        fun y(v: Float) = (picture.top + v * k).toInt()
        val found = "Found 12 on this screen. Number 1 is tapped first. Touch another number to use that one."
        service.swipe(x(cx - half), y(cy - half), x(cx + half), y(cy + half), 700)
        device.waitFor(found)
        device.screenshot("10-found")

        // The same with the screenshot zoomed in two and a half times around that box.
        service.pinch(x(cx), y(cy), from = 60, to = 150)
        device.screenshot("10-zoomed")
        service.swipe(x(cx - half * 2.5f), y(cy - half * 2.5f), x(cx + half * 2.5f), y(cy + half * 2.5f), 700)
        device.waitFor(found)
        device.screenshot("10-found-zoomed")
        device.touch("Use this")
        device.screenshot("11-picked")
        val picked = (app.workflows.get(w.id)!!.steps[0].action as Action.Tap).target as Selector.Image
        assertTrue("picked the symbol", picked.anyBackground)

        // Run: three rounds with new shapes and colors, each until no box with the symbol is left.
        for (round in 1..3) {
            deal(round)
            waitForScore(round)
            val run = Workflow(
                name = "Round $round", targetPackage = BOXES,
                steps = listOf(Step(action = Action.Loop(30, Condition.ElementGone(picked), listOf(Step(action = Action.Tap(picked), verify = Condition.ScreenChanged()))))),
            )
            val started = System.currentTimeMillis()
            val end = device.run(run) { delay(4_000); if (round == 2) device.screenshot("12-running") }
            val seconds = (System.currentTimeMillis() - started) / 1000
            device.screenshot("13-round-$round")
            println("BOXES round $round: ${score()}, ${end.state}, $seconds s, retries ${end.retries}")
            end.expect(RunState.COMPLETED)
            assertEquals("Round $round: opened 12, wrong 0", score())
        }
    }
}
