package com.autopilot.core

import com.autopilot.core.detect.*
import com.autopilot.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DetectTest {
    private fun snap(nodes: List<UiNode>, frame: ScreenFrame? = null, pkg: String = APP) = ScreenSnapshot(0, pkg, 1080, 1920, nodes, frame)
    private val none = ElementLocator({ _, _, _ -> emptyList() }, { emptyList() })
    private fun ElementLocator.at(s: ScreenSnapshot, t: Selector, min: Float = .85f) = runBlocking { locate(s, t, min) }

    @Test fun scores() {
        assertEquals(1f, TextScore.score("  Sign   IN ", "sign in", TextMatch.EXACT))
        assertEquals(0f, TextScore.score("Sign in now", "sign in", TextMatch.EXACT))
        assertTrue(TextScore.score("Turn On", "on", TextMatch.CONTAINS) >= .9f)
        assertTrue(TextScore.score("Continue", "on", TextMatch.CONTAINS) < .85f)
        assertTrue(TextScore.score("Settlngs", "Settings", TextMatch.FUZZY) > .85f)
        assertTrue(TextScore.score("Battery", "Settings", TextMatch.FUZZY) < .5f)
        assertEquals(1f, TextScore.score("ЭХЛЭХ", "Эхлэх", TextMatch.EXACT))
    }

    @Test fun `prefers exact over partial and child over container`() {
        val s = snap(listOf(node("OK, got it", 0, 0), node("OK", 0, 500, 1000, 300), node("OK", 400, 600, 100, 50)))
        assertEquals(Bounds(400, 600, 500, 650), none.at(s, Selector.Text("OK")).found!!.bounds)
    }

    @Test fun `occurrence follows reading order`() {
        val s = snap(listOf(node("Add", 600, 905), node("Add", 10, 900), node("Add", 10, 100)))
        fun top(i: Int) = none.at(s, Selector.Text("Add", occurrence = i)).found?.bounds?.let { it.left to it.top }
        assertEquals(10 to 100, top(0)); assertEquals(10 to 900, top(1)); assertEquals(600 to 905, top(2)); assertNull(top(3))
    }

    @Test fun `region and view id`() {
        val s = snap(listOf(node("Add", 10, 100, id = "a:id/one"), node("Add", 10, 1500, id = "a:id/two")))
        assertEquals(1500, none.at(s, Selector.Text("Add", region = RelRect(0f, .5f, 1f, 1f))).found!!.bounds.top)
        assertEquals(1500, none.at(s, Selector.ViewId("two")).found!!.bounds.top)
        assertNull(none.at(s, Selector.ViewId("b:id/two")).found)
    }

    @Test fun `ocr taps the matching word, scaled to the screen, and runs once per frame`() {
        var calls = 0
        val loc = ElementLocator({ _, _, _ -> emptyList() }, {
            calls++
            listOf(TextLine(listOf(TextWord("Cancel", Bounds(50, 400, 150, 430)), TextWord("OK", Bounds(350, 400, 400, 430))), .95f))
        })
        val s = snap(emptyList(), FakeFrame(7))
        assertEquals(Bounds(700, 800, 800, 860), loc.at(s, Selector.Text("OK")).found!!.bounds)
        assertEquals(DetectionSource.OCR, loc.at(s, Selector.Text("cancel")).found!!.source)
        assertNull(loc.at(s, Selector.Text("OK", match = TextMatch.EXACT)).found)
        assertNull(loc.at(s, Selector.Text("OK", useOcr = false)).found)
        assertEquals(1, calls)
    }

    @Test fun `frame change ignores the status bar`() {
        fun sig(mask: Bounds? = null, f: (Int, Int) -> Int) = FrameSignature.sample(540, 960, mask, f)
        val base = sig { _, _ -> 100 }
        assertEquals(0f, base.changeFrom(sig { _, y -> if (y < 40) 255 else 100 }))
        assertEquals(.5f, base.changeFrom(sig { _, y -> if (y >= 480) 200 else 100 }), .03f)
        // A change confined to AutoPilot's own controls does not count.
        val pill = Bounds(0, 600, 200, 660)
        assertEquals(0f, base.changeFrom(sig(pill) { x, y -> if (pill.contains(x, y)) 255 else 100 }))
    }

    @Test fun `snapshot change`() {
        val a = snap(listOf(node("A", 0, 0), node("B", 0, 500)))
        assertEquals(0f, a.changeFrom(snap(listOf(node("B", 0, 500), node("A", 0, 0)))))
        assertTrue(a.changeFrom(snap(listOf(node("A", 0, 0), node("C", 0, 500)))) > .5f)
        assertEquals(1f, a.changeFrom(snap(a.nodes, pkg = "x")))
    }
}
