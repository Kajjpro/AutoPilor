package com.autopilot.core

import com.autopilot.core.detect.*
import com.autopilot.core.engine.*
import com.autopilot.core.model.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class EngineTest {

    @Test fun `detect, tap, wait for transition, act again and verify`() = runBlocking {
        val r = Rig()
        var screen = "home"; var changeAt = Long.MAX_VALUE
        r.device.nodes = {
            if (r.clock.time >= changeAt) screen = "detail"
            when (screen) {
                "home" -> listOf(node("Start", 100, 100), node("Header", 0, 0, 1080, 60))
                "detail" -> listOf(node("Collect", 300, 900), node("Level 2", 0, 0, 1080, 60))
                else -> listOf(node("Done", 300, 900))
            }
        }
        r.device.onTap = { n -> if (n?.text == "Start") changeAt = r.clock.time + 1500 else if (n?.text == "Collect") { changeAt = Long.MAX_VALUE; screen = "end" } }
        val out = r.engine.run(flow(tap("Start"), Step(action = Action.WaitForTransition()), tap("Collect", visible("Done"))))
        assertEquals(out.detail, RunState.COMPLETED, out.state)
        assertEquals(listOf<String?>("Start", "Collect"), r.device.taps)
        assertEquals(3, out.completedActions)
        assertEquals(200 to 140, r.device.tapPoints[0])
    }

    @Test fun `late effect is not tapped twice`() = runBlocking {
        val r = Rig()
        var at = Long.MAX_VALUE
        // The button stays on screen, and the result appears just after the verification window closes.
        r.device.nodes = { listOf(node("Buy", 100, 100)) + if (r.clock.time >= at) listOf(node("Order placed", 100, 500)) else emptyList() }
        r.device.onTap = { if (at == Long.MAX_VALUE) at = r.clock.time + 5600 }
        val out = r.engine.run(flow(tap("Buy", visible("Order placed"))))
        assertEquals(RunState.COMPLETED, out.state)
        assertEquals(1, r.device.taps.size)
        assertEquals(1, out.retries)
    }

    @Test fun `tap is retried when it really had no effect`() = runBlocking {
        val r = Rig()
        r.device.nodes = { if (r.device.taps.size < 2) listOf(node("Go", 10, 10)) else listOf(node("Ok then", 10, 10)) }
        val out = r.engine.run(flow(tap("Go", visible("Ok then"))))
        assertEquals(RunState.COMPLETED, out.state)
        assertEquals(2, r.device.taps.size)
    }

    @Test fun `fails after retries and sends nothing else`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Go", 10, 10), node("Next", 10, 300)) }
        val out = r.engine.run(flow(tap("Go", visible("Never")), tap("Next")))
        assertEquals(RunState.FAILED, out.state)
        assertEquals(3, r.device.taps.size)
        assertFalse("Next" in r.device.taps)
    }

    @Test fun `low confidence stops safely without tapping`() = runBlocking {
        val r = Rig(images = { _, _ -> listOf(ImageMatch(Bounds(10, 10, 50, 50), 0.78f)) })
        r.device.frame = { FakeFrame(1) }
        val out = r.engine.run(flow(Step(action = Action.Tap(Selector.Image("t", "coin")), policy = StepPolicy(onFailure = FailureMode.SKIP))))
        assertEquals(RunState.STOPPED, out.state)
        assertTrue(out.detail, "78%" in out.detail)
        assertTrue(r.device.taps.isEmpty())
    }

    @Test fun `clearly absent image is an ordinary failure`() = runBlocking {
        val r = Rig(images = { _, _ -> listOf(ImageMatch(Bounds(10, 10, 50, 50), 0.40f)) })
        r.device.frame = { FakeFrame(1) }
        val out = r.engine.run(flow(Step(action = Action.Tap(Selector.Image("t", "coin")), policy = StepPolicy(retries = 0, onFailure = FailureMode.SKIP))))
        assertEquals(RunState.COMPLETED, out.state)
        assertTrue(r.device.taps.isEmpty())
    }

    @Test fun `image matches are mapped from frame to screen pixels`() = runBlocking {
        val r = Rig(images = { _, _ -> listOf(ImageMatch(Bounds(100, 200, 140, 240), 0.97f)) })
        r.device.frame = { FakeFrame(1) }
        r.engine.run(flow(Step(action = Action.Tap(Selector.Image("t")))))
        assertEquals(listOf(240 to 440), r.device.tapPoints)
    }

    @Test fun `interruption is dismissed and the step continues`() = runBlocking {
        val r = Rig()
        var popup = true
        r.device.nodes = { if (popup) listOf(node("Rate us", 100, 800), node("Not now", 100, 1000)) else listOf(node("Go", 10, 10)) }
        r.device.onTap = { if (it?.text == "Not now") popup = false }
        val w = flow(tap("Go")).copy(interruptions = listOf(InterruptionRule(name = "Rating", trigger = visible("Rate us"), response = Response.TapElement(Selector.Text("Not now")))))
        val out = r.engine.run(w)
        assertEquals(RunState.COMPLETED, out.state)
        assertEquals(listOf<String?>("Not now", "Go"), r.device.taps)
        assertEquals(1, out.recoveries)
    }

    @Test fun `pop-up that blocks opening the app is dismissed`() = runBlocking {
        val r = Rig()
        var popup = true
        r.device.pkg = "android"
        r.device.onLaunch = { if (!popup) r.device.pkg = it }
        r.device.nodes = { if (popup) listOf(node("Launcher isn't responding", 100, 800), node("Wait", 100, 1000)) else listOf(node("Go", 10, 10)) }
        r.device.onTap = { if (it?.text == "Wait") popup = false }
        val rule = InterruptionRule(name = "Not responding", trigger = visible("isn't responding"), response = Response.TapElement(Selector.Text("Wait")))
        val out = r.engine.run(flow(tap("Go"), target = APP).copy(interruptions = listOf(rule)))
        assertEquals(out.detail, RunState.COMPLETED, out.state)
        assertEquals(listOf<String?>("Wait", "Go"), r.device.taps)
    }

    @Test fun `taps even when the scores of many matches keep changing`() = runBlocking {
        // Sixteen similar boxes. Animation keeps the first one dipping below the threshold at every second look.
        var look = 0
        val r = Rig(images = { _, _ ->
            look++
            List(16) { i -> ImageMatch(Bounds(20 + i % 4 * 130, 200 + i / 4 * 130, 90 + i % 4 * 130, 270 + i / 4 * 130), if (i == 0 && look % 2 == 0) 0.80f else 0.90f) }
        })
        r.device.frame = { FakeFrame(r.clock.time) }
        val out = r.engine.run(flow(Step(action = Action.Tap(Selector.Image("box", anyBackground = true)), policy = StepPolicy(timeoutMs = 3000, retries = 0))))
        assertEquals(out.detail, RunState.COMPLETED, out.state)
        assertEquals(1, r.device.taps.size)
    }

    @Test fun `looks under its own controls before giving up or calling something gone`() = runBlocking {
        // The last box is hidden by AutoPilot's floating strip until that moves.
        lateinit var r: Rig
        r = Rig(images = { _, _ -> if (r.device.uncovered == 1 && r.device.taps.isEmpty()) listOf(ImageMatch(Bounds(10, 400, 70, 460), 0.95f)) else emptyList() })
        r.device.frame = { FakeFrame(r.clock.time) }
        val box = Selector.Image("box", anyBackground = true)
        r.engine.run(flow(Step(action = Action.Loop(5, Condition.ElementGone(box), listOf(Step(action = Action.Tap(box)))))))
        assertEquals(1, r.device.taps.size)
    }

    @Test fun `stops with a clear reason when screen capture is off`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Go", 10, 10)) }
        val out = r.engine.run(flow(Step(action = Action.Tap(Selector.Image("box")), policy = StepPolicy(onFailure = FailureMode.SKIP))).copy(repeatCount = 0))
        assertEquals(RunState.STOPPED, out.state)
        assertTrue(out.detail, "screen capture" in out.detail)
        assertTrue(r.clock.time < 30_000)
    }

    @Test fun `delay between steps applies to every step`() = runBlocking {
        val r = Rig()
        val times = mutableListOf<Long>()
        r.device.nodes = { listOf(node("A", 10, 10), node("B", 10, 300), node("C", 10, 600)) }
        r.device.onTap = { times += r.clock.time }
        r.engine.run(flow(tap("A"), tap("B"), tap("C")).copy(stepDelayMs = 1000))
        assertEquals(3, times.size)
        assertTrue(times.toString(), times.first() >= 1000 && times.zipWithNext().all { (a, b) -> b - a in 1000..2200 })
    }

    @Test fun `loop until gone is not ended by a single missed look`() = runBlocking {
        var left = 5
        var looks = 0
        val r = Rig(images = { _, _ -> looks++; if (looks % 4 == 0) emptyList() else List(left) { ImageMatch(Bounds(10 + it * 90, 100, 70 + it * 90, 160), 0.95f) } })
        r.device.frame = { FakeFrame(r.clock.time) }
        r.device.onTap = { left-- }
        val box = Selector.Image("box", anyBackground = true)
        r.engine.run(flow(Step(action = Action.Loop(20, Condition.ElementGone(box), listOf(Step(action = Action.Tap(box)))))))
        assertEquals(0, left)
    }

    @Test fun `interruption that never goes away ends the run`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Ad", 100, 800)) }
        val w = flow(tap("Go")).copy(interruptions = listOf(InterruptionRule(name = "Ad", trigger = visible("Ad"), response = Response.PressBack, maxTimes = 3)))
        assertEquals(RunState.FAILED, r.engine.run(w).state)
        assertEquals(3, r.device.system.size)
    }

    @Test fun `returns to the target app with Back, then by relaunching`() = runBlocking {
        val r = Rig()
        var strayed = false
        r.device.pkg = "launcher"
        r.device.nodes = { listOf(node(if (r.device.pkg == APP) "Go" else "Browser", 10, 10)) }
        r.device.onLaunch = { r.device.pkg = it; if (!strayed) { strayed = true; r.device.pkg = it } }
        var first = true
        val w = flow(Step(action = Action.Delay(100)), tap("Go"), target = APP)
        // Stray to a browser after the first observation that follows launch.
        val inner = r.device.nodes
        r.device.nodes = { if (first && r.clock.time > 50) { first = false; r.device.pkg = "browser" }; inner() }
        val out = r.engine.run(w)
        assertEquals(out.detail, RunState.COMPLETED, out.state)
        assertEquals(listOf(SystemAction.BACK), r.device.system)
        assertEquals(listOf(APP, APP), r.device.launched)
        assertEquals(listOf<String?>("Go"), r.device.taps)
    }

    @Test fun `gives the user time in the notification shade before closing it`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Go", 10, 10)) }
        r.device.onLaunch = { r.device.pkg = "com.android.systemui" }
        var backAt = 0L
        r.device.onSystem = { backAt = r.clock.time; r.device.pkg = APP }
        r.device.pkg = APP
        r.device.onTap = { if (r.device.taps.size == 1) r.device.pkg = "com.android.systemui" }
        r.device.onLaunch = { r.device.pkg = it }
        assertEquals(RunState.COMPLETED, r.engine.run(flow(tap("Go"), tap("Go"), target = APP)).state)
        assertTrue("$backAt", backAt >= 6000)
    }

    @Test fun `permission dialog and lock screen stop the run`() = runBlocking {
        for (setup in listOf<(FakeDevice) -> Unit>({ it.pkg = "com.android.permissioncontroller" }, { it.locked = true })) {
            val r = Rig()
            r.device.nodes = { listOf(node("Go", 10, 10)) }
            setup(r.device)
            assertEquals(RunState.STOPPED, r.engine.run(flow(tap("Go"))).state)
            assertTrue(r.device.taps.isEmpty())
        }
    }

    @Test fun `waits while AutoPilot itself is open`() = runBlocking {
        val r = Rig()
        r.device.nodes = { r.device.pkg = if (r.clock.time < 5000) SELF else APP; listOf(node("Go", 10, 10)) }
        r.device.pkg = SELF
        assertEquals(RunState.COMPLETED, r.engine.run(flow(tap("Go"))).state)
        assertTrue(r.clock.time >= 5000)
        assertEquals(1, r.device.taps.size)
    }

    @Test fun `moving element is not tapped until it settles`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Go", 10, (1000 - r.clock.time.toInt()).coerceAtLeast(100))) }
        r.engine.run(flow(tap("Go")))
        assertEquals(140, r.device.tapPoints.single().second)
    }

    @Test fun `disabled button is waited for`() = runBlocking {
        val r = Rig()
        var tappedAt = 0L
        r.device.nodes = { listOf(node("Go", 10, 10, enabled = r.clock.time > 3000)) }
        r.device.onTap = { tappedAt = r.clock.time }
        assertEquals(RunState.COMPLETED, r.engine.run(flow(tap("Go"))).state)
        assertTrue(tappedAt > 3000)
    }

    @Test fun `repeated taps on one spot keep their distance`() = runBlocking {
        val r = Rig(speed = 3f)
        val times = mutableListOf<Long>()
        r.device.nodes = { listOf(node("Hit", 10, 10)) }
        r.device.onTap = { times += r.clock.time }
        r.engine.run(flow(Step(action = Action.Loop(times = 5, steps = listOf(tap("Hit", policy = StepPolicy(delayAfterMs = 0)))))))
        assertEquals(5, times.size)
        assertTrue(times.toString(), times.zipWithNext().all { (a, b) -> b - a >= 500 })
    }

    @Test fun `conditions, loops until and explicit stop`() = runBlocking {
        val r = Rig()
        var n = 0
        r.device.nodes = { listOf(node("Add", 10, 10), node("Count $n", 10, 500)) }
        r.device.onTap = { n++ }
        val w = flow(
            Step(action = Action.Loop(times = 10, until = visible("Count 3"), steps = listOf(tap("Add", Condition.ScreenChanged())))),
            Step(action = Action.If(visible("Count 9"), then = listOf(tap("Nope")), otherwise = listOf(Step(action = Action.Stop(true, "all good")))), policy = StepPolicy(timeoutMs = 300)),
            tap("Add"),
        )
        val out = r.engine.run(w)
        assertEquals(RunState.COMPLETED, out.state)
        assertEquals("all good", out.detail)
        assertEquals(3, n)
    }

    @Test fun `repeat count and restart mode`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Go", 10, 10)) }
        assertEquals(4, r.engine.run(flow(tap("Go")).copy(repeatCount = 4)).completedActions)
        val bad = flow(tap("Gone", policy = StepPolicy(timeoutMs = 500, retries = 0, onFailure = FailureMode.RESTART))).copy(repeatCount = 0)
        val out = r.engine.run(bad)
        assertEquals(RunState.FAILED, out.state)
        assertEquals(3, out.iteration)
    }

    @Test fun `time limit applies to endless runs`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Go", 10, 10)) }
        val out = r.engine.run(flow(tap("Go")).copy(repeatCount = 0, maxRuntimeMinutes = 2))
        assertEquals(RunState.STOPPED, out.state)
        assertTrue(r.clock.time in 120_000..125_000)
    }

    @Test fun `cancelling stops input immediately`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Go", 10, 10)) }
        lateinit var job: Job
        r.device.onTap = { if (r.device.taps.size == 3) job.cancel() }
        job = launch(start = CoroutineStart.LAZY) { r.engine.run(flow(tap("Go")).copy(repeatCount = 0)) }
        job.start(); job.join()
        assertEquals(3, r.device.taps.size)
        assertEquals(RunState.STOPPED, r.engine.status.value.state)
    }

    @Test fun `pause holds input until resume`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Go", 10, 10)) }
        r.device.onTap = { if (r.device.taps.size == 1) r.engine.pause() }
        val job = launch { r.engine.run(flow(tap("Go"), tap("Go"))) }
        while (r.engine.status.value.state != RunState.PAUSED) yield()
        repeat(200) { yield() }
        assertEquals(1, r.device.taps.size)
        r.engine.resume(); job.join()
        assertEquals(2, r.device.taps.size)
    }

    @Test fun `never types into a password field and never logs typed text`() = runBlocking {
        val r = Rig()
        r.device.nodes = { listOf(node("Password", 10, 10, editable = true, password = true), node("Notes", 10, 400, editable = true)) }
        val ok = r.engine.run(flow(Step(action = Action.TypeText("s3cret", Selector.Text("Notes")))))
        assertEquals(RunState.COMPLETED, ok.state)
        assertTrue(r.logs.none { "s3cret" in it.message })
        val no = r.engine.run(flow(Step(action = Action.TypeText("x", Selector.Text("Password")))))
        assertEquals(RunState.STOPPED, no.state)
        assertEquals(listOf("s3cret"), r.device.typed)
    }

    @Test fun `gone needs two misses and is not fooled by a near match`() = runBlocking {
        var score = 0.95f
        val r = Rig(images = { _, _ -> listOf(ImageMatch(Bounds(0, 0, 9, 9), score)) })
        r.device.frame = { FakeFrame(1) }
        val step = Step(action = Action.WaitFor(Condition.ElementGone(Selector.Image("spinner"))), policy = StepPolicy(timeoutMs = 1000, retries = 0))
        score = 0.80f
        assertEquals(RunState.FAILED, r.engine.run(flow(step)).state)
        score = 0.3f
        assertEquals(RunState.COMPLETED, r.engine.run(flow(step)).state)
    }
}
