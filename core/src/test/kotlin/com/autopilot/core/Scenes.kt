package com.autopilot.core

import java.awt.BasicStroke
import java.awt.Color
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.AffineTransform
import java.awt.geom.Arc2D
import java.awt.geom.Area
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Draws one symbol centered at the origin inside a square of side 1. */
class Glyph(val name: String, val paint: (Graphics2D, Color?) -> Unit)

class Placed(val glyph: String, val grey: Boolean, val cx: Double, val cy: Double, val size: Double)
class Scene(val image: BufferedImage, val placed: List<Placed>)

/** Game-like screens: a grid of differently shaped, colored and textured boxes that share a center symbol. */
object Scenes {
    private fun poly(n: Int, r1: Double, r2: Double = r1, turn: Double = -PI / 2) = Path2D.Double().apply {
        for (i in 0 until n) {
            val r = if (i % 2 == 0) r1 else r2
            val a = turn + 2 * PI * i / n
            if (i == 0) moveTo(r * cos(a), r * sin(a)) else lineTo(r * cos(a), r * sin(a))
        }
        closePath()
    }

    private fun blob(rnd: Random) = Path2D.Double().apply {
        val k = 9
        val rs = DoubleArray(k) { 0.40 + rnd.nextDouble() * 0.12 }
        fun p(i: Int): Pair<Double, Double> { val a = 2 * PI * i / k; val r = rs[(i + k) % k]; return r * cos(a) to r * sin(a) }
        val (sx, sy) = p(0); val (lx, ly) = p(k - 1)
        moveTo((sx + lx) / 2, (sy + ly) / 2)
        for (i in 0 until k) { val (x, y) = p(i); val (nx, ny) = p(i + 1); quadTo(x, y, (x + nx) / 2, (y + ny) / 2) }
        closePath()
    }

    fun boxShape(i: Int, rnd: Random): Shape = when (i % 16) {
        0 -> RoundRectangle2D.Double(-.46, -.46, .92, .92, .2, .2)
        1 -> Ellipse2D.Double(-.48, -.48, .96, .96)
        2 -> poly(6, .50)
        3 -> poly(10, .56, .42)
        4 -> poly(4, .58)
        5 -> blob(rnd)
        6 -> poly(8, .50)
        7 -> poly(5, .54)
        8 -> Rectangle2D.Double(-.44, -.50, .88, 1.0)
        9 -> Path2D.Double().apply { moveTo(-.45, -.45); lineTo(.45, -.45); lineTo(.45, .1); quadTo(.4, .45, .0, .55); quadTo(-.4, .45, -.45, .1); closePath() }
        10 -> Area(Ellipse2D.Double(-.5, -.3, .6, .6)).apply { add(Area(Ellipse2D.Double(-.1, -.35, .6, .65))); add(Area(Ellipse2D.Double(-.35, -.5, .7, .7))); add(Area(Ellipse2D.Double(-.35, -.15, .7, .6))) }
        11 -> poly(6, .52, turn = 0.0)
        12 -> RoundRectangle2D.Double(-.52, -.38, 1.04, .76, .5, .5)
        13 -> poly(12, .54, .44)
        14 -> blob(rnd)
        else -> RoundRectangle2D.Double(-.42, -.48, .84, .96, .35, .35)
    }

    private val palette = intArrayOf(0x3A7BD5, 0xD5483A, 0x3DA35D, 0x8E44AD, 0xE67E22, 0x16A085, 0x34495E, 0xC2185B, 0x5D4037, 0x00838F, 0x9E9D24, 0x512DA8, 0xAD1457, 0x2E7D32, 0x1565C0, 0x6D4C41)

    private fun paintBox(g: Graphics2D, i: Int, rnd: Random, textured: Boolean) {
        val shape = boxShape(i, rnd)
        val base = Color(palette[(i + rnd.nextInt(3)) % palette.size])
        g.color = Color(0, 0, 0, 90)
        g.fill(AffineTransform.getTranslateInstance(.02, .05).createTransformedShape(shape))
        g.paint = when (rnd.nextInt(3)) {
            0 -> base
            1 -> GradientPaint(0f, -.5f, base.brighter(), 0f, .5f, base.darker())
            else -> GradientPaint(-.5f, -.5f, base, .5f, .5f, base.darker())
        }
        g.fill(shape)
        if (textured) {
            val old = g.clip
            g.clip(shape)
            repeat(7) {
                g.color = Color(255, 255, 255, 14 + rnd.nextInt(26))
                val x = rnd.nextDouble() - .5; val y = rnd.nextDouble() - .5; val s = .1 + rnd.nextDouble() * .4
                if (rnd.nextBoolean()) g.fill(Ellipse2D.Double(x, y, s, s)) else g.fill(Rectangle2D.Double(x, y, s * 1.6, s * .25))
            }
            g.clip = old
        }
        g.stroke = BasicStroke(.02f + rnd.nextFloat() * .04f)
        g.color = if (rnd.nextBoolean()) base.darker().darker() else Color(255, 236, 190)
        g.draw(shape)
    }

    // ---- Symbols. Drawn from plain geometry, so they look the same on every machine. ----

    private fun question(): Area {
        val hook = Path2D.Double()
        hook.append(Arc2D.Double(-.24, -.42, .48, .46, 170.0, -235.0, Arc2D.OPEN), false)
        hook.lineTo(.0, .17)
        val a = Area(BasicStroke(.15f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(hook))
        a.add(Area(Ellipse2D.Double(-.09, .28, .18, .18)))
        return a
    }
    private fun exclaim() = Area(RoundRectangle2D.Double(-.09, -.45, .18, .62, .16, .16)).apply { add(Area(Ellipse2D.Double(-.1, .27, .2, .2))) }
    private fun two() = Path2D.Double().apply {
        append(Arc2D.Double(-.24, -.42, .48, .46, 170.0, -215.0, Arc2D.OPEN), false); lineTo(-.24, .38); lineTo(.26, .38)
    }.let { Area(BasicStroke(.15f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(it)) }
    private fun bolt() = Area(Path2D.Double().apply { moveTo(.08, -.48); lineTo(-.26, .08); lineTo(-.02, .08); lineTo(-.1, .48); lineTo(.28, -.1); lineTo(.03, -.1); closePath() })
    private fun star() = Area(poly(10, .46, .2))
    private fun check() = Path2D.Double().apply { moveTo(-.34, .02); lineTo(-.08, .28); lineTo(.36, -.26) }
        .let { Area(BasicStroke(.13f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(it)) }
    private fun dotQuestion() = question().apply { transform(AffineTransform.getTranslateInstance(.16, .0)); add(Area(Ellipse2D.Double(-.44, -.08, .16, .16))) }
    private fun cross() = Area(BasicStroke(.14f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(Path2D.Double().apply { moveTo(-.3, -.3); lineTo(.3, .3); moveTo(.3, -.3); lineTo(-.3, .3) }))

    fun flat(name: String, shape: Shape, fill: Color, outline: Color? = null) = Glyph(name) { g, tint ->
        if (outline != null) { g.stroke = BasicStroke(.12f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.color = outline; g.draw(shape) }
        g.color = tint ?: fill
        g.fill(shape)
    }

    val question = flat("question", question(), Color.WHITE)
    val questionOutlined = flat("questionOutlined", question(), Color.WHITE, Color(40, 25, 60))
    val dotQuestion = flat("dotQuestion", dotQuestion(), Color(255, 226, 80))
    val exclaim = flat("exclaim", exclaim(), Color.WHITE)
    val exclaimOutlined = flat("exclaimOutlined", exclaim(), Color.WHITE, Color(40, 25, 60))
    val two = flat("two", two(), Color.WHITE)
    val twoOutlined = flat("twoOutlined", two(), Color.WHITE, Color(40, 25, 60))
    val boltGlyph = flat("bolt", bolt(), Color(255, 214, 51), Color(120, 60, 0))
    val starGlyph = flat("star", star(), Color(255, 214, 51))
    val checkGlyph = flat("check", check(), Color(190, 255, 170))
    val crossGlyph = flat("cross", cross(), Color.WHITE)
    val coin = Glyph("coin") { g, tint ->
        g.color = Color(140, 90, 10); g.fill(Ellipse2D.Double(-.46, -.46, .92, .92))
        g.color = tint ?: Color(248, 200, 56); g.fill(Ellipse2D.Double(-.39, -.39, .78, .78))
        g.color = Color(150, 96, 12); g.fill(AffineTransform.getScaleInstance(.5, .5).createTransformedShape(poly(4, .9)))
    }
    val gift = Glyph("gift") { g, tint ->
        g.color = tint ?: Color(226, 54, 74); g.fill(Rectangle2D.Double(-.36, -.14, .72, .56)); g.fill(Rectangle2D.Double(-.42, -.3, .84, .18))
        g.color = Color(255, 225, 120); g.fill(Rectangle2D.Double(-.07, -.3, .14, .72))
        g.stroke = BasicStroke(.07f); g.draw(Ellipse2D.Double(-.26, -.48, .24, .18)); g.draw(Ellipse2D.Double(.02, -.48, .24, .18))
    }

    class Look(
        val sizeJitter: Double = .0, val turnJitter: Double = .0, val moveJitter: Double = .03,
        val textured: Boolean = true, val symbolSize: Double = .42, val brightness: Double = .0,
        /** Busy artwork: strong texture and glow behind the symbol, sparkles in front of it. */
        val busy: Boolean = false,
    )

    /** [glyphs] gives the symbol for each of the 16 boxes, or null for an empty one. */
    fun grid(seed: Int, glyphs: List<Glyph?>, look: Look = Look(), grey: Set<Int> = emptySet(), boxSeed: Int = seed, w: Int = 1080, h: Int = 2412, out: Int = 720): Scene {
        val im = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = im.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        val bg = Random(boxSeed * 31 + 7)
        g.paint = GradientPaint(0f, 0f, Color(palette[bg.nextInt(16)]).darker().darker(), 0f, h.toFloat(), Color(24, 26, 44))
        g.fillRect(0, 0, w, h)
        repeat(90) {
            g.color = Color(bg.nextInt(256), bg.nextInt(256), bg.nextInt(256), 30 + bg.nextInt(120))
            val s = 8 + bg.nextInt(70)
            when (bg.nextInt(3)) { 0 -> g.fillOval(bg.nextInt(w), bg.nextInt(h), s, s); 1 -> g.fillRect(bg.nextInt(w), bg.nextInt(h), s * 2, s / 3); else -> g.drawOval(bg.nextInt(w), bg.nextInt(h), s, s) }
        }
        val rnd = Random(seed * 17 + 3)
        val cell = w / 4.0
        val top = h * .28
        val placed = ArrayList<Placed>()
        for (i in 0 until 16) {
            val size = cell * .84
            val cx = cell * (i % 4 + .5) + (rnd.nextDouble() - .5) * cell * look.moveJitter
            val cy = top + cell * (i / 4 + .5) + (rnd.nextDouble() - .5) * cell * look.moveJitter
            val saved = g.transform
            g.translate(cx, cy); g.scale(size, size)
            paintBox(g, i, Random(boxSeed * 101 + i), look.textured)
            g.transform = saved
            val glyph = glyphs[i] ?: continue
            if (look.busy) {
                val art = Random(boxSeed * 977 + i)
                g.translate(cx, cy); g.scale(size, size)
                val old = g.clip
                g.clip(boxShape(i, Random(boxSeed * 101 + i)))
                repeat(12) {
                    g.color = Color(art.nextInt(256), art.nextInt(256), art.nextInt(256), 40 + art.nextInt(70))
                    val x = art.nextDouble() - .5; val y = art.nextDouble() - .5; val s = .08 + art.nextDouble() * .35
                    when (art.nextInt(3)) { 0 -> g.fill(Ellipse2D.Double(x, y, s, s)); 1 -> g.fill(Rectangle2D.Double(x, y, s * 1.5, s * .3)); else -> { g.stroke = BasicStroke(.02f); g.draw(Ellipse2D.Double(x, y, s, s)) } }
                }
                g.clip = old
                g.paint = java.awt.RadialGradientPaint(0f, 0f, .36f, floatArrayOf(0f, 1f), arrayOf(Color(255, 250, 200, 120), Color(255, 250, 200, 0)))
                g.fill(Ellipse2D.Double(-.36, -.36, .72, .72))
                g.transform = saved
            }
            val s = size * look.symbolSize * (1 + (rnd.nextDouble() * 2 - 1) * look.sizeJitter)
            g.translate(cx, cy); g.rotate((rnd.nextDouble() * 2 - 1) * look.turnJitter); g.scale(s, s)
            glyph.paint(g, if (i in grey) Color(128, 128, 128) else null)
            g.transform = saved
            if (look.busy) {
                g.color = Color(255, 255, 230, 230)
                repeat(4) { val r = s * (.03 + rnd.nextDouble() * .05); g.fill(Ellipse2D.Double(cx + (rnd.nextDouble() - .5) * size * .8 - r, cy + (rnd.nextDouble() - .5) * size * .8 - r, 2 * r, 2 * r)) }
            }
            val k = out.toDouble() / w
            placed += Placed(glyph.name, i in grey, cx * k, cy * k, s * k)
        }
        // Ordinary interface text around the boxes.
        g.color = Color(235, 235, 245)
        for (r in 0 until 5) for (c in 0 until 16) g.fillRoundRect(60 + c * 58, 180 + r * 62 + (c % 3) * 4, 18 + (c * 7 + r * 5) % 26, 30, 8, 8)
        if (look.brightness != .0) {
            val b = 1 + (rnd.nextDouble() * 2 - 1) * look.brightness
            g.color = if (b < 1) Color(0, 0, 0, ((1 - b) * 255).toInt()) else Color(255, 255, 255, ((b - 1) * 255).toInt())
            g.fillRect(0, 0, w, h)
        }
        g.dispose()
        if (out == w) return Scene(im, placed)
        // The phone's graphics chip shrinks the captured picture with plain bilinear sampling.
        val small = BufferedImage(out, h * out / w, BufferedImage.TYPE_INT_RGB)
        small.createGraphics().apply { setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR); drawImage(im, 0, 0, small.width, small.height, null); dispose() }
        return Scene(small, placed)
    }
}
