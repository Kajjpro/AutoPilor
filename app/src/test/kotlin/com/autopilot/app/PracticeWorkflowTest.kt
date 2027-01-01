package com.autopilot.app

import com.autopilot.app.data.practiceWorkflow
import com.autopilot.app.platform.PRACTICE_PACKAGE
import com.autopilot.core.detect.ElementLocator
import com.autopilot.core.detect.ScreenSnapshot
import com.autopilot.core.detect.UiNode
import com.autopilot.core.engine.AutomationEngine
import com.autopilot.core.engine.DeviceController
import com.autopilot.core.engine.EngineClock
import com.autopilot.core.engine.EngineConfig
import com.autopilot.core.engine.RunState
import com.autopilot.core.model.Bounds
import com.autopilot.core.model.SystemAction
import com.autopilot.core.model.WorkflowJson
import com.autopilot.core.model.WorkflowValidator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plays the shipped sample workflow against a model of the practice screen with the same delays and pop-up. */
class PracticeWorkflowTest {
    private var time = 0L

    private inner class Game : DeviceController {
        var stage = "start"; var coins = 0; var popup = false
        var loadedAt = 0L; var readyAt = 0L; var popupAt = Long.MAX_VALUE
        val taps = mutableListOf<String>()

        private fun tick() {
            if (stage == "loading" && time >= loadedAt) stage = "play"
            if (time >= popupAt) { popup = true; popupAt = Long.MAX_VALUE }
        }

        fun nodes(): List<UiNode> {
            tick()
            fun n(t: String, y: Int, on: Boolean = true) = UiNode(text = t, bounds = Bounds(300, y, 780, y + 100), enabled = on)
            if (popup) return listOf(n("Enjoying the practice?", 800), n("Rate", 1200), n("Not now", 1000))
            return when (stage) {
                "start" -> listOf(n("Practice screen", 700), n("Start level", 1000))
                "loading" -> listOf(n("Loading level", 1000))
                "play" -> listOf(n("$coins of 3 coins", 800), n("Collect coin", 1000, time >= readyAt && coins < 3), n("Finish", 1200, time >= readyAt && coins == 3))
                else -> listOf(n("Level complete", 900))
            }
        }

        override suspend fun tap(x: Int, y: Int): Boolean {
            val hit = nodes().firstOrNull { it.bounds.contains(x, y) && it.enabled } ?: return true
            taps += hit.text!!
            when (hit.text) {
                "Start level" -> { stage = "loading"; loadedAt = time + 1500 }
                "Collect coin" -> { coins++; readyAt = time + 700; if (coins == 1) popupAt = time + 700 }
                "Finish" -> stage = "done"
                "Not now", "Rate" -> popup = false
            }
            return true
        }

        override suspend fun longPress(x: Int, y: Int, durationMs: Long) = true
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = true
        override suspend fun typeText(text: String, at: Bounds?) = true
        override suspend fun system(action: SystemAction) = true
        override suspend fun launchApp(packageName: String) = packageName == PRACTICE_PACKAGE
    }

    @Test fun `sample workflow is valid and completes the practice level`() = runBlocking {
        val w = practiceWorkflow()
        assertTrue(WorkflowValidator.validate(w) { false }.isEmpty())
        assertEquals(w, WorkflowJson.decode(WorkflowJson.encode(w)))

        val game = Game()
        val engine = AutomationEngine(
            game, { ScreenSnapshot(time, PRACTICE_PACKAGE, 1080, 1920, game.nodes()) },
            ElementLocator({ _, _, _ -> emptyList() }, { emptyList() }),
            object : EngineClock {
                override fun now() = time
                override suspend fun sleep(ms: Long) { time += ms.coerceAtLeast(1) }
            },
            { }, EngineConfig("com.autopilot.app"),
        )
        val end = engine.run(w)
        assertEquals(end.detail, RunState.COMPLETED, end.state)
        assertEquals(listOf("Start level", "Collect coin", "Not now", "Collect coin", "Collect coin", "Finish"), game.taps)
        assertEquals(1, end.recoveries)
    }
}
