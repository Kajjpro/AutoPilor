package com.autopilot.core

import com.autopilot.core.detect.ImageMatch
import com.autopilot.core.detect.Picture
import com.autopilot.core.detect.SymbolMatcher
import com.autopilot.core.detect.SymbolScene
import com.autopilot.core.model.Bounds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** Sixteen boxes of different shapes and colors share a center symbol; the symbol must be found on all of them. */
class SymbolMatcherTest {
    init { System.setProperty("java.awt.headless", "true") }

    private fun picture(s: Scene) = s.image.let { Picture(it.width, it.height, IntArray(it.width * it.height).also { p -> s.image.getRGB(0, 0, it.width, it.height, p, 0, it.width) }) }

    /** A box the way a finger draws it: every side is off by its own amount. */
    private fun fingerBox(p: Placed, rnd: Random): Bounds {
        fun m() = p.size * (0.50 + rnd.nextDouble() * 0.30)
        return Bounds((p.cx - m()).toInt(), (p.cy - m()).toInt(), (p.cx + m()).toInt(), (p.cy + m()).toInt())
    }

    private class Result(var wanted: Int = 0, var found: Int = 0, var wrong: Int = 0)

    private fun Result.count(scene: Scene, name: String, matches: List<ImageMatch>) {
        val good = matches.filter { it.score >= 0.85f }
        val real = scene.placed.filter { it.glyph == name && !it.grey }
        fun Placed.hitBy(m: ImageMatch) = abs(m.bounds.centerX - cx) < size * 0.35 && abs(m.bounds.centerY - cy) < size * 0.35
        wanted += real.size
        found += real.count { p -> good.any(p::hitBy) }
        wrong += good.count { m -> real.none { it.hitBy(m) } }
    }

    private fun search(glyph: Glyph, look: Scenes.Look, seed: Int, glyphs: List<Glyph?> = List(16) { glyph }, grey: Set<Int> = emptySet()): Pair<Scene, List<ImageMatch>> = runBlocking {
        val shown = Scenes.grid(seed, glyphs, look, grey)
        val later = Scenes.grid(seed + 100, glyphs, look, grey, boxSeed = seed)
        val target = shown.placed.filter { it.glyph == glyph.name && !it.grey }.let { it[seed % it.size] }
        val cut = SymbolMatcher.cutOut(SymbolScene(picture(shown)), fingerBox(target, Random(seed)))
        later to (cut?.let { SymbolMatcher.find(SymbolScene(picture(later)), it.template) } ?: emptyList())
    }

    @Test fun `finds the symbol on every box`() {
        for (g in listOf(Scenes.question, Scenes.dotQuestion, Scenes.starGlyph, Scenes.coin)) for (seed in 1..2) {
            val r = Result()
            val (scene, matches) = search(g, Scenes.Look(), seed)
            r.count(scene, g.name, matches)
            assertEquals("${g.name} $seed", 16 to 0, r.found to r.wrong)
        }
    }

    @Test fun `copes with other sizes, tilts and busy artwork`() {
        val r = Result()
        val looks = listOf(Scenes.Look(sizeJitter = .15, turnJitter = .14, brightness = .08), Scenes.Look(sizeJitter = .1, turnJitter = .08, busy = true), Scenes.Look(symbolSize = .22))
        for (g in listOf(Scenes.question, Scenes.boltGlyph, Scenes.gift)) for (look in looks) for (seed in 1..2) search(g, look, seed).let { (s, m) -> r.count(s, g.name, m) }
        // Nine in ten is the agreed bar for artwork this restless; the picker shows the count, so a poor cut-out is noticed.
        assertTrue("found ${r.found} of ${r.wanted}", r.found >= r.wanted * 0.90)
        assertTrue("${r.wrong} wrong", r.wrong <= 1)
    }

    @Test fun `leaves similar, greyed-out and empty boxes alone`() {
        val r = Result()
        for (seed in 1..3) {
            val kind = List(16) { it }.shuffled(Random(seed))
            val glyphs = List(16) { i -> when { kind[i] < 9 -> Scenes.question; kind[i] < 12 -> Scenes.two; kind[i] < 13 -> Scenes.exclaim; kind[i] < 15 -> Scenes.question; else -> null } }
            val grey = (0 until 16).filter { kind[it] in 13..14 }.toSet()
            search(Scenes.question, Scenes.Look(), seed, glyphs, grey).let { (s, m) -> r.count(s, "question", m) }
        }
        assertEquals(27 to 0, r.found to r.wrong)
    }

    @Test fun `an area without a symbol gives nothing`() = runBlocking {
        val plain = Picture(300, 300, IntArray(300 * 300) { 0x204060 })
        assertNull(SymbolMatcher.cutOut(SymbolScene(plain), Bounds(50, 50, 120, 120)))
    }
}
