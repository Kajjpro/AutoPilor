package com.autopilot.core.detect

import com.autopilot.core.model.Bounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** An image as packed RGB pixels, row by row. The top byte is ignored. */
class Picture(val width: Int, val height: Int, val pixels: IntArray) {
    init { require(width > 0 && height > 0 && pixels.size >= width * height) }

    /** Half the size, averaging each 2x2 block. */
    fun half(): Picture {
        val w = max(1, width / 2)
        val h = max(1, height / 2)
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * 2 * width + x * 2
            val right = if (x * 2 + 1 < width) 1 else 0
            val down = if (y * 2 + 1 < height) width else 0
            val a = pixels[i]; val b = pixels[i + right]; val c = pixels[i + down]; val d = pixels[i + down + right]
            // Red and blue are summed together in one integer, green in another.
            val rb = (a and RB) + (b and RB) + (c and RB) + (d and RB)
            val g = (a and G) + (b and G) + (c and G) + (d and G)
            out[y * w + x] = ((rb ushr 2) and RB) or ((g ushr 2) and G)
        }
        return Picture(w, h, out)
    }

    fun cut(b: Bounds): Picture {
        val w = b.width
        val out = IntArray(w * b.height)
        for (y in 0 until b.height) System.arraycopy(pixels, (b.top + y) * width + b.left, out, y * w, w)
        return Picture(w, b.height, out)
    }

    private companion object { const val RB = 0xFF00FF; const val G = 0x00FF00 }
}

/**
 * Which way the outlines run at every pixel.
 *
 * Each pixel holds the cosine and sine of twice the outline's angle, or zero where there is no outline. Doubling the
 * angle makes a light symbol on a dark box and a dark symbol on a light box look the same.
 */
internal class EdgeMap(val width: Int, val height: Int, val v: ByteArray) {
    companion object {
        /** Weakest color step that counts as an outline, in Sobel units (four times the color difference). */
        const val WEAK = 36

        suspend fun of(p: Picture): EdgeMap {
            val v = ByteArray(p.width * p.height * 2)
            inBands(p.height) { from, to ->
                forEachGradient(p, from, to) { i, gx, gy, m2 ->
                    if (m2 >= WEAK * WEAK) {
                        v[i * 2] = ((gx * gx - gy * gy) * 127 / m2).toByte()
                        v[i * 2 + 1] = (2 * gx * gy * 127 / m2).toByte()
                    }
                }
            }
            return EdgeMap(p.width, p.height, v)
        }
    }
}

/** Splits rows among the processor's cores. */
private suspend fun inBands(height: Int, work: (from: Int, to: Int) -> Unit) = coroutineScope {
    val bands = if (height < 200) 1 else Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
    (0 until bands).map { b -> async(Dispatchers.Default) { work(height * b / bands, height * (b + 1) / bands) } }.awaitAll()
    Unit
}

/** The three color channels side by side in one Long, 21 bits each, so they can be added in a single step. */
private fun spread(p: Int): Long = (p and 0xFF).toLong() or ((p and 0xFF00).toLong() shl 13) or ((p and 0xFF0000).toLong() shl 26)

private const val LANE = 0x1FFFFFL
private const val ONE = 1L or (1L shl 21) or (1L shl 42)

/** Calls [emit] with the gradient of whichever color channel changes most, for every pixel that is not on the border. */
private inline fun forEachGradient(p: Picture, from: Int, to: Int, emit: (index: Int, gx: Int, gy: Int, m2: Int) -> Unit) {
    val w = p.width
    val px = p.pixels
    val sum = LongArray(w)
    val dif = LongArray(w)
    for (y in max(from, 1) until min(to, p.height - 1)) {
        val row = y * w
        for (x in 0 until w) {
            val a = spread(px[row - w + x])
            val c = spread(px[row + w + x])
            sum[x] = a + 2 * spread(px[row + x]) + c
            dif[x] = c + ONE * 256 - a
        }
        for (x in 1 until w - 1) {
            val dx = sum[x + 1] + ONE * 1024 - sum[x - 1]
            val dy = dif[x - 1] + 2 * dif[x] + dif[x + 1]
            var gx = (dx and LANE).toInt() - 1024
            var gy = (dy and LANE).toInt() - 1024
            var m2 = gx * gx + gy * gy
            val gx2 = ((dx ushr 21) and LANE).toInt() - 1024
            val gy2 = ((dy ushr 21) and LANE).toInt() - 1024
            val n2 = gx2 * gx2 + gy2 * gy2
            if (n2 > m2) { gx = gx2; gy = gy2; m2 = n2 }
            val gx3 = (dx ushr 42).toInt() - 1024
            val gy3 = (dy ushr 42).toInt() - 1024
            val n3 = gx3 * gx3 + gy3 * gy3
            if (n3 > m2) { gx = gx3; gy = gy3; m2 = n3 }
            emit(row + x, gx, gy, m2)
        }
    }
}

/** What makes a symbol recognizable: points along its outline, and samples of its own color and of what surrounds it. */
internal class Symbol(
    /** Points relative to the symbol's center, ordered so that the first few already cover the whole shape. */
    val x: FloatArray, val y: FloatArray,
    /** Outline direction at each point, as in [EdgeMap]. */
    val c: FloatArray, val s: FloatArray,
    /** Places that show the symbol's own color. */
    val inkX: FloatArray, val inkY: FloatArray, val ink: IntArray,
    /** Places just outside the symbol. Their color may be anything except the symbol's. */
    val paperX: FloatArray, val paperY: FloatArray,
    val width: Float, val height: Float,
    /** The symbol's center within the picture it was cut from. */
    val centerX: Float, val centerY: Float,
) {
    val oneColor: Boolean = ink.isNotEmpty() && ink.all { colorDistance(it, ink[0]) < 45f }

    /** Samples grouped by color, so that losing one of several colors is noticed. Stray samples are left out. */
    val inkGroups: List<List<Int>> = colorGroups(ink.indices.toList()) { ink[it] }.filter { it.size >= max(4, ink.size / 10) }.ifEmpty { listOf(ink.indices.toList()) }

    /** Groups neighboring points, so a missing piece of the symbol shows up as one bad group. */
    val section: IntArray = run {
        val n = x.size
        val k = (n / 10).coerceIn(3, SECTIONS)
        val cx = FloatArray(k) { x[it] }
        val cy = FloatArray(k) { y[it] }
        val id = IntArray(n)
        repeat(6) {
            for (i in 0 until n) id[i] = (0 until k).minByOrNull { (x[i] - cx[it]) * (x[i] - cx[it]) + (y[i] - cy[it]) * (y[i] - cy[it]) }!!
            for (j in 0 until k) {
                var sx = 0f; var sy = 0f; var c = 0
                for (i in 0 until n) if (id[i] == j) { sx += x[i]; sy += y[i]; c++ }
                if (c > 0) { cx[j] = sx / c; cy[j] = sy / c }
            }
        }
        id
    }

    companion object {
        private const val MAX_POINTS = 96
        const val MIN_POINTS = 14
        const val SECTIONS = 8
        private const val MAX_SAMPLES = 48

        /**
         * @param marks what each pixel is, when that is already known; see [SymbolTemplate].
         * @return null when the picture has no clear symbol, such as a plain area or a few stray pixels.
         */
        fun from(p: Picture, marks: ByteArray? = null): Symbol? {
            val o = Outline.of(p) ?: return null
            if (marks == null) return o.withoutSurroundings().let { if (it.size < MIN_POINTS) null else of(p, o, it) }
            val chosen = o.ridge.filter { marks[it].toInt() and OUTLINE != 0 }
            if (chosen.size < MIN_POINTS) return null
            val ink = marks.indices.filter { marks[it].toInt() and INK != 0 }
            return of(p, o, chosen, ink) { marks[it].toInt() and OUTLINE != 0 && o.part[it] > 0 }
        }

        const val OUTLINE = 1
        const val INK = 2

        fun of(p: Picture, o: Outline, chosen: List<Int>): Symbol {
            val parts = chosen.mapTo(HashSet()) { o.part[it] }
            return of(p, o, chosen, emptyList()) { o.part[it] in parts }
        }

        private fun of(p: Picture, o: Outline, chosen: List<Int>, knownInk: List<Int>, border: (Int) -> Boolean): Symbol {
            val w = p.width
            var left = w; var top = p.height; var right = 0; var bottom = 0
            for (i in chosen) { left = min(left, i % w); right = max(right, i % w); top = min(top, i / w); bottom = max(bottom, i / w) }
            val cx = (left + right) / 2f
            val cy = (top + bottom) / 2f
            val order = spreadOut(chosen, MAX_POINTS, w)
            val inks = if (knownInk.size >= 6) evenly(p, knownInk) else inkSamples(p, left, top, right, bottom, border)
            // Just outside the outline, far enough away to be clear of its soft edge. Skipped where another stroke is that close.
            val papers = if (inks.isEmpty()) inks else spreadOut(chosen, MAX_SAMPLES, w).toList().mapNotNull { i ->
                listOf(1, -1).map { o.beside(i, it, 3.4f) }.filter { j -> inks.minOf { colorDistance(p.pixels[it], p.pixels[j]) } > 45f }.maxByOrNull { j -> colorDistance(p.pixels[inks[0]], p.pixels[j]) }
            }.toIntArray()
            return Symbol(
                FloatArray(order.size) { order[it] % w - cx }, FloatArray(order.size) { order[it] / w - cy },
                FloatArray(order.size) { o.cos2(order[it]) }, FloatArray(order.size) { o.sin2(order[it]) },
                FloatArray(inks.size) { inks[it] % w - cx }, FloatArray(inks.size) { inks[it] / w - cy }, IntArray(inks.size) { p.pixels[inks[it]] },
                FloatArray(papers.size) { papers[it] % w - cx }, FloatArray(papers.size) { papers[it] / w - cy },
                right - left + 1f, bottom - top + 1f, cx, cy,
            )
        }

        /** Picks up to [count] pixels, each as far as possible from those already picked. */
        private fun spreadOut(from: List<Int>, count: Int, w: Int): IntArray {
            val n = from.size
            val dist = IntArray(n) { Int.MAX_VALUE }
            val out = IntArray(min(count, n))
            var at = 0
            for (k in out.indices) {
                out[k] = from[at]
                val x = from[at] % w; val y = from[at] / w
                var far = 0
                for (j in 0 until n) {
                    val dx = from[j] % w - x; val dy = from[j] / w - y
                    val d = dx * dx + dy * dy
                    if (d < dist[j]) dist[j] = d
                    if (dist[j] > dist[far]) far = j
                }
                at = far
            }
            return out
        }

        /** Finds pixels showing the symbol's color: those least like the background right around it. */
        private fun inkSamples(p: Picture, left: Int, top: Int, right: Int, bottom: Int, outline: (Int) -> Boolean): IntArray {
            val none = IntArray(0)
            val w = p.width
            val h = p.height
            // Background: everything reachable from the picture's border without crossing the symbol's outline.
            val outside = BooleanArray(w * h)
            val stack = ArrayDeque<Int>()
            fun visit(x: Int, y: Int) { val i = y * w + x; if (!outside[i] && !outline(i)) { outside[i] = true; stack.addLast(i) } }
            for (x in 0 until w) { visit(x, 0); visit(x, h - 1) }
            for (y in 0 until h) { visit(0, y); visit(w - 1, y) }
            while (stack.isNotEmpty()) {
                val i = stack.removeLast(); val x = i % w; val y = i / w
                if (x > 0) visit(x - 1, y)
                if (x < w - 1) visit(x + 1, y)
                if (y > 0) visit(x, y - 1)
                if (y < h - 1) visit(x, y + 1)
            }
            // Only background that lies right next to the outline says something about the symbol.
            val near = ArrayList<Int>()
            for (y in max(0, top - 3)..min(h - 1, bottom + 3)) for (x in max(0, left - 3)..min(w - 1, right + 3)) {
                if (!outside[y * w + x]) continue
                var touching = false
                for (ny in max(0, y - 2)..min(h - 1, y + 2)) for (nx in max(0, x - 2)..min(w - 1, x + 2)) if (outline(ny * w + nx)) touching = true
                if (touching) near += y * w + x
            }
            if (near.size < 8) return none
            fun median(shift: Int) = near.map { p.pixels[it] shr shift and 0xFF }.sorted()[near.size / 2]
            val back = (median(16) shl 16) or (median(8) shl 8) or median(0)

            val inBox = ArrayList<Int>()
            for (y in top..bottom) for (x in left..right) if (!outside[y * w + x]) inBox += y * w + x
            if (inBox.size < 4) return none
            val d = inBox.map { colorDistance(p.pixels[it], back) }
            val high = d.sorted()[(d.size * 0.9f).toInt().coerceAtMost(d.lastIndex)]
            if (high < 40) return none
            // Solid areas inside the outline, except holes that show the background. Thin lines have no solid area, so use their middle.
            val solid = inBox.filterIndexed { k, i -> !outline(i) && d[k] >= 0.35f * high }
            val core = if (solid.size >= 12) solid else inBox.filterIndexed { k, _ -> d[k] >= 0.75f * high }
            return if (core.size < 4) none else evenly(p, core)
        }

        /** Samples every color the symbol has, not just the one that covers most of it. */
        private fun evenly(p: Picture, pixels: List<Int>): IntArray {
            val groups = colorGroups(pixels) { p.pixels[it] }.filter { it.size >= max(4, pixels.size / 20) }.ifEmpty { listOf(pixels) }.take(4)
            return groups.map { spreadOut(it, MAX_SAMPLES / groups.size, p.width) }.reduce(IntArray::plus)
        }

        /** Groups items of similar color, largest group first. */
        private fun colorGroups(items: List<Int>, color: (Int) -> Int): List<List<Int>> {
            val groups = ArrayList<MutableList<Int>>()
            for (i in items) (groups.firstOrNull { colorDistance(color(it[0]), color(i)) < 60f } ?: ArrayList<Int>().also { groups += it }) += i
            return groups.sortedByDescending { it.size }
        }
    }
}

/** The clear outlines in a small picture, grouped into connected parts. */
internal class Outline private constructor(
    private val w: Int, private val h: Int,
    private val gx: IntArray, private val gy: IntArray, private val m: FloatArray,
    /** Which connected part each outline pixel belongs to; 0 where there is no outline. */
    val part: IntArray,
    /** The middle of each outline's thickness, one pixel wide. */
    val ridge: List<Int>,
) {
    fun cos2(i: Int) = (gx[i].toFloat() * gx[i] - gy[i].toFloat() * gy[i]) / (m[i] * m[i])
    fun sin2(i: Int) = 2f * gx[i] * gy[i] / (m[i] * m[i])

    /** The pixel a little to one side ([side] = 1) or the other (-1) of an outline pixel, across the outline. */
    fun beside(i: Int, side: Int, distance: Float = 1.8f): Int {
        val x = (i % w + side * distance * gx[i] / m[i]).roundToInt().coerceIn(0, w - 1)
        val y = (i / w + side * distance * gy[i] / m[i]).roundToInt().coerceIn(0, h - 1)
        return y * w + x
    }

    /** Outlines that run off the picture belong to the box around the symbol, not to the symbol. */
    fun withoutSurroundings(): List<Int> {
        val cut = HashSet<Int>()
        for (y in 0 until h) for (x in 0 until w) if (x <= 1 || y <= 1 || x >= w - 2 || y >= h - 2) cut += part[y * w + x]
        val inside = ridge.filter { part[it] !in cut }
        return if (inside.size >= Symbol.MIN_POINTS && spans(inside, 0.4f)) inside else ridge
    }

    /** True when the pixels stretch over at least [share] of the picture's width or height. */
    fun spans(pixels: List<Int>, share: Float): Boolean {
        if (pixels.isEmpty()) return false
        return pixels.maxOf { it % w } - pixels.minOf { it % w } >= share * w || pixels.maxOf { it / w } - pixels.minOf { it / w } >= share * h
    }

    companion object {
        fun of(p: Picture): Outline? {
            val w = p.width
            val h = p.height
            if (w < 7 || h < 7) return null
            val gx = IntArray(w * h)
            val gy = IntArray(w * h)
            val m = FloatArray(w * h)
            forEachGradient(p, 0, h) { i, a, b, m2 -> gx[i] = a; gy[i] = b; m[i] = sqrt(m2.toFloat()) }
            val visible = m.filter { it >= EdgeMap.WEAK }.sorted()
            if (visible.size < Symbol.MIN_POINTS) return null
            val strong = max(1.5f * EdgeMap.WEAK, 0.35f * visible[(visible.size * 0.95f).toInt().coerceAtMost(visible.lastIndex)])
            val part = components(w, h) { m[it] >= strong }
            return Outline(w, h, gx, gy, m, part, (0 until w * h).filter { i -> part[i] > 0 && isRidge(m, gx[i], gy[i], i, w) })
        }

        private fun isRidge(m: FloatArray, gx: Int, gy: Int, i: Int, w: Int): Boolean {
            val ax = abs(gx); val ay = abs(gy)
            val step = when {
                ax > 2 * ay -> 1
                ay > 2 * ax -> w
                (gx > 0) == (gy > 0) -> w + 1
                else -> w - 1
            }
            return m[i] >= m[i - step] && m[i] >= m[i + step]
        }

        private inline fun components(w: Int, h: Int, member: (Int) -> Boolean): IntArray {
            val id = IntArray(w * h)
            val stack = IntArray(w * h)
            var next = 0
            for (start in id.indices) {
                if (id[start] != 0 || !member(start)) continue
                next++
                var n = 0
                stack[n++] = start
                id[start] = next
                while (n > 0) {
                    val i = stack[--n]
                    val x = i % w
                    val y = i / w
                    for (dy in -1..1) for (dx in -1..1) {
                        val nx = x + dx; val ny = y + dy
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                        val j = ny * w + nx
                        if (id[j] == 0 && member(j)) { id[j] = next; stack[n++] = j }
                    }
                }
            }
            return id
        }
    }
}

internal fun colorDistance(a: Int, b: Int): Float {
    val r = (a shr 16 and 0xFF) - (b shr 16 and 0xFF)
    val g = (a shr 8 and 0xFF) - (b shr 8 and 0xFF)
    val l = (a and 0xFF) - (b and 0xFF)
    return sqrt((r * r + g * g + l * l).toFloat())
}

/**
 * A symbol cut out of a screenshot, ready to be searched for at any size.
 *
 * @param marks one value per pixel, as worked out by [SymbolMatcher.cutOut]: 1 for the symbol's outline, 2 for the
 * symbol's own color, 3 for both, 0 for anything else.
 */
class SymbolTemplate(val crop: Picture, val marks: ByteArray? = null) {
    private val levels = arrayOfNulls<Symbol>(LEVELS)
    private val made = BooleanArray(LEVELS)

    init { require(marks == null || marks.size == crop.width * crop.height) }

    internal fun at(level: Int): Symbol? = synchronized(this) {
        if (!made[level]) {
            var p = crop
            var k = marks
            repeat(level) {
                k = k?.let { half(it, p.width, p.height) }
                p = p.half()
            }
            levels[level] = Symbol.from(p, k)
            made[level] = true
        }
        levels[level]
    }

    /** False when there is nothing distinctive to look for. */
    val usable: Boolean get() = at(0) != null

    internal companion object {
        const val LEVELS = 4

        /** A half-size pixel is outline if any part of it was, but shows the symbol's color only if all of it did. */
        private fun half(k: ByteArray, w: Int, h: Int): ByteArray {
            val nw = max(1, w / 2); val nh = max(1, h / 2)
            return ByteArray(nw * nh) { i ->
                var any = 0
                var all = 3
                for (dy in 0..1) for (dx in 0..1) {
                    val x = min(w - 1, i % nw * 2 + dx); val y = min(h - 1, i / nw * 2 + dy)
                    any = any or k[y * w + x].toInt()
                    all = all and k[y * w + x].toInt()
                }
                ((any and Symbol.OUTLINE) or (all and Symbol.INK)).toByte()
            }
        }
    }
}

/** A screenshot prepared for searching. Several symbols can be looked up in it without repeating the work. */
class SymbolScene(private val picture: Picture) {
    private val pictures = arrayOfNulls<Picture>(SymbolTemplate.LEVELS)
    private val maps = arrayOfNulls<EdgeMap>(SymbolTemplate.LEVELS)
    val width: Int get() = picture.width
    val height: Int get() = picture.height

    internal fun picture(level: Int): Picture = pictures[level] ?: (if (level == 0) picture else picture(level - 1).half()).also { pictures[level] = it }
    internal suspend fun edges(level: Int): EdgeMap = maps[level] ?: EdgeMap.of(picture(level)).also { maps[level] = it }
}

/** The symbol found inside a roughly drawn box: where it is, and which pixels there belong to it. */
class Cutout(val bounds: Bounds, val template: SymbolTemplate)

/**
 * Finds a symbol whatever shape or color is behind it.
 *
 * Ordinary picture matching compares every pixel, background included, so the same icon on a different box scores
 * low. Here only the symbol's outline is compared, by direction, and then the symbol's own color is checked.
 */
object SymbolMatcher {
    private val SCALES = floatArrayOf(0.78f, 0.86f, 0.93f, 1f, 1.08f, 1.17f, 1.27f)
    private val FINE_SCALES = floatArrayOf(0.93f, 0.965f, 1f, 1.035f, 1.07f)
    private val FINE_TURNS = floatArrayOf(-6f, -3f, 0f, 3f, 6f)
    private val TURNS = floatArrayOf(-11f, 0f, 11f)
    private const val MAX_CANDIDATES = 120
    const val MAX_MATCHES = 60
    private const val FULL = 127 * 127
    private const val WORKING_SIZE = 64

    /** The symbol's points at one size and tilt, as offsets into the edge map. */
    private class Pose(symbol: Symbol, val scale: Float, val turn: Float, mapWidth: Int) {
        val n = symbol.x.size
        val offset = IntArray(n)
        val c = IntArray(n)
        val s = IntArray(n)
        var left = 0; var right = 0; var top = 0; var bottom = 0

        init {
            val a = turn * PI.toFloat() / 180
            val ca = cos(a); val sa = sin(a)
            val c2 = cos(2 * a); val s2 = sin(2 * a)
            for (i in 0 until n) {
                val x = (scale * (symbol.x[i] * ca - symbol.y[i] * sa)).roundToInt()
                val y = (scale * (symbol.x[i] * sa + symbol.y[i] * ca)).roundToInt()
                offset[i] = (y * mapWidth + x) * 2
                c[i] = (127 * (symbol.c[i] * c2 - symbol.s[i] * s2)).roundToInt()
                s[i] = (127 * (symbol.c[i] * s2 + symbol.s[i] * c2)).roundToInt()
                left = min(left, x); right = max(right, x); top = min(top, y); bottom = max(bottom, y)
            }
        }

        private val section = symbol.section

        /**
         * Agreement measured section by section, letting each shift by a pixel, since artwork is never scaled perfectly evenly.
         * Returns the overall average and the worst section.
         */
        fun sections(x: Int, y: Int, m: EdgeMap): Pair<Float, Float> {
            val count = IntArray(Symbol.SECTIONS)
            for (k in section) count[k]++
            val best = IntArray(Symbol.SECTIONS) { Int.MIN_VALUE }
            val v = m.v
            for (dy in -1..1) for (dx in -1..1) {
                if (!fits(x + dx, y + dy, m)) continue
                val at = ((y + dy) * m.width + x + dx) * 2
                val sum = IntArray(Symbol.SECTIONS)
                for (i in 0 until n) { val j = at + offset[i]; sum[section[i]] += c[i] * v[j] + s[i] * v[j + 1] }
                for (k in sum.indices) if (sum[k] > best[k]) best[k] = sum[k]
            }
            var total = 0f
            var worst = 1f
            for (k in best.indices) if (count[k] > 0) {
                total += best[k].toFloat() / FULL
                if (count[k] >= 6) worst = min(worst, best[k].toFloat() / (FULL * count[k]))
            }
            return total / n to worst
        }

        fun fits(x: Int, y: Int, m: EdgeMap) = x + left >= 0 && y + top >= 0 && x + right < m.width && y + bottom < m.height

        /** Average agreement in direction, from -1 to 1. */
        fun score(x: Int, y: Int, m: EdgeMap): Float {
            if (!fits(x, y, m)) return -1f
            val at = (y * m.width + x) * 2
            val v = m.v
            var sum = 0
            for (i in 0 until n) { val j = at + offset[i]; sum += c[i] * v[j] + s[i] * v[j + 1] }
            return sum.toFloat() / (n * FULL)
        }
    }

    /** A place where the symbol may be, in pixels of the level searched. */
    internal class Hit(val x: Int, val y: Int, val outline: Float, val scale: Float, val turn: Float, val worst: Float = 1f, val color: Float = 1f) {
        private val ca = cos(turn * PI.toFloat() / 180)
        private val sa = sin(turn * PI.toFloat() / 180)
        fun mapX(px: Float, py: Float) = x + (scale * (px * ca - py * sa)).roundToInt()
        fun mapY(px: Float, py: Float) = y + (scale * (px * sa + py * ca)).roundToInt()
        val score: Float get() = confidence(outline, worst) * color
    }

    /**
     * @param scale expected size ratio between this screen and the one the symbol was cut from.
     * @return matches in scene pixels, best first. Scores run from 0 to 1; real matches are normally above 0.9.
     */
    suspend fun find(scene: SymbolScene, template: SymbolTemplate, scale: Float = 1f, region: Bounds? = null): List<ImageMatch> {
        val level = levelFor(template, scale) ?: return emptyList()
        val symbol = template.at(level)!!
        val size = 1 shl level
        return search(scene, symbol, level, scale, region).map { h ->
            val w = symbol.width * h.scale / 2
            val t = symbol.height * h.scale / 2
            ImageMatch(
                Bounds(((h.x - w) * size).roundToInt(), ((h.y - t) * size).roundToInt(), ((h.x + w) * size).roundToInt(), ((h.y + t) * size).roundToInt()),
                h.score,
            )
        }
    }

    /** The level at which the symbol is at most [WORKING_SIZE] pixels: enough detail, and no more work than needed. */
    private fun levelFor(template: SymbolTemplate, scale: Float): Int? {
        val full = template.at(0) ?: return null
        var level = 0
        while (level < SymbolTemplate.LEVELS - 1 && max(full.width, full.height) * scale / (1 shl level) > WORKING_SIZE && template.at(level + 1) != null) level++
        return level
    }

    internal suspend fun search(scene: SymbolScene, symbol: Symbol, level: Int, scale: Float, region: Bounds?): List<Hit> {
        val map = scene.edges(level)
        val picture = scene.picture(level)
        val coarse = coroutineScope {
            SCALES.flatMap { s -> TURNS.map { t -> s to t } }.map { (s, t) ->
                async(Dispatchers.Default) { scan(map, Pose(symbol, scale * s, t, map.width), level, region) }
            }.awaitAll().flatten()
        }
        val w = symbol.width * scale
        val h = symbol.height * scale
        // Candidates this close together are the same symbol. Thin symbols need the allowance of their longer side.
        val apartX = max(w, h / 2)
        val apartY = max(h, w / 2)
        val best = distinct(coarse.sortedByDescending { it.outline }, apartX * 0.3f, apartY * 0.3f, MAX_CANDIDATES)
        val fine = coroutineScope {
            best.chunked(best.size / 8 + 1).map { part ->
                async(Dispatchers.Default) { part.map { refine(map, symbol, it) } }
            }.awaitAll().flatten()
        }
        return distinct(fine.sortedByDescending { it.outline }, apartX * 0.6f, apartY * 0.6f, MAX_MATCHES)
            .map {
                val (overall, worst) = Pose(symbol, it.scale, it.turn, map.width).sections(it.x, it.y, map)
                Hit(it.x, it.y, overall, it.scale, it.turn, worst, colorAgreement(picture, symbol, it))
            }
            .sortedByDescending { it.score }
    }

    /** Tries every second position, giving up on each as soon as the first points disagree. */
    private fun scan(m: EdgeMap, pose: Pose, level: Int, region: Bounds?): List<Hit> {
        val out = ArrayList<Hit>()
        val v = m.v
        val n = min(pose.n, 40)
        val quick = min(8, n)
        val middle = min(20, n)
        val x0 = max(-pose.left, (region?.left ?: 0) shr level)
        val x1 = min(m.width - 1 - pose.right, (region?.right ?: Int.MAX_VALUE) shr level)
        val y0 = max(-pose.top, (region?.top ?: 0) shr level)
        val y1 = min(m.height - 1 - pose.bottom, (region?.bottom ?: Int.MAX_VALUE) shr level)
        for (y in y0..y1 step 2) for (x in x0..x1 step 2) {
            val at = (y * m.width + x) * 2
            var sum = 0
            var i = 0
            while (i < quick) { val j = at + pose.offset[i]; sum += pose.c[i] * v[j] + pose.s[i] * v[j + 1]; i++ }
            if (sum < quick * (FULL * 15 / 100)) continue
            while (i < middle) { val j = at + pose.offset[i]; sum += pose.c[i] * v[j] + pose.s[i] * v[j + 1]; i++ }
            if (sum < middle * (FULL * 28 / 100)) continue
            while (i < n) { val j = at + pose.offset[i]; sum += pose.c[i] * v[j] + pose.s[i] * v[j + 1]; i++ }
            if (sum >= n * (FULL * 38 / 100)) out += Hit(x, y, sum.toFloat() / (n * FULL), pose.scale, pose.turn)
        }
        return out
    }

    /** Settles the exact position, size and tilt. */
    private fun refine(m: EdgeMap, symbol: Symbol, start: Hit): Hit {
        var best = Hit(start.x, start.y, Pose(symbol, start.scale, start.turn, m.width).score(start.x, start.y, m), start.scale, start.turn)
        for (round in 0 until 2) {
            val from = best
            val reach = if (round == 0) 3 else 1
            for (fs in FINE_SCALES) for (ft in FINE_TURNS) {
                if (round == 1 && (abs(fs - 1f) > 0.04f || abs(ft) > 3f)) continue
                val pose = Pose(symbol, from.scale * (if (round == 0) fs else 1 + (fs - 1) / 2), from.turn + (if (round == 0) ft else ft / 2), m.width)
                for (dy in -reach..reach) for (dx in -reach..reach) {
                    val s = pose.score(from.x + dx, from.y + dy, m)
                    if (s > best.outline) best = Hit(from.x + dx, from.y + dy, s, pose.scale, pose.turn)
                }
            }
        }
        return best
    }

    /** Turns outline agreement into a score on the same scale as ordinary picture matching. */
    internal fun confidence(overall: Float, worst: Float): Float {
        var base = 1f
        for (k in 1 until CURVE.size) {
            val (x1, y1) = CURVE[k]
            val (x0, y0) = CURVE[k - 1]
            if (overall <= x1) { base = y0 + (y1 - y0) * ((overall - x0) / (x1 - x0)).coerceIn(0f, 1f); break }
        }
        // A whole section missing means a different symbol, however well the rest fits.
        return base * (0.55f + 0.45f * ((worst - 0.25f) / 0.35f).coerceIn(0f, 1f))
    }

    private val CURVE = listOf(0f to 0f, 0.50f to 0.30f, 0.70f to 0.65f, 0.80f to 0.87f, 0.90f to 0.96f, 1f to 1f)

    /** 1 when the symbol has the expected color and stands out from what is around it; lower when it is greyed out or something else. */
    private fun colorAgreement(p: Picture, symbol: Symbol, h: Hit): Float {
        if (symbol.ink.isEmpty()) return 1f
        // Judged by the color that fits worst: a greyed-out symbol often keeps its dark border and only loses its fill.
        val off = symbol.inkGroups.maxOf { group ->
            val errors = group.map { colorAt(p, h, symbol.inkX[it], symbol.inkY[it], symbol.ink[it]) }.sorted()
            errors[errors.size * 6 / 10]
        }
        val ink = 1f - 0.75f * ((off - 60f) / 90f).coerceIn(0f, 1f)
        if (!symbol.oneColor) return ink
        var same = 0
        var seen = 0
        for (i in symbol.paperX.indices) {
            val x = h.mapX(symbol.paperX[i], symbol.paperY[i])
            val y = h.mapY(symbol.paperX[i], symbol.paperY[i])
            if (x < 0 || y < 0 || x >= p.width || y >= p.height) continue
            seen++
            if (colorDistance(p.pixels[y * p.width + x], symbol.ink[0]) < 30f) same++
        }
        val surrounded = if (seen == 0) 0f else same.toFloat() / seen
        return ink * (1f - 0.6f * ((surrounded - 0.35f) / 0.35f).coerceIn(0f, 1f))
    }

    private fun distinct(sorted: List<Hit>, apartX: Float, apartY: Float, limit: Int): List<Hit> {
        val out = ArrayList<Hit>()
        for (h in sorted) {
            if (out.size >= limit) break
            if (out.none { abs(it.x - h.x) < apartX && abs(it.y - h.y) < apartY }) out += h
        }
        return out
    }

    // ---- Working out what the user meant ----

    /**
     * Works out which part of a roughly drawn [box] is the symbol.
     *
     * A finger is imprecise: the box may cut off a dot or include the edge of whatever the symbol sits on. Outlines
     * that continue past the box are treated as surroundings. Then, if the same symbol is elsewhere on the screen,
     * whatever those places have in common is the symbol, and whatever differs is not.
     */
    suspend fun cutOut(scene: SymbolScene, box: Bounds): Cutout? {
        var level = 0
        while (level < SymbolTemplate.LEVELS - 1 && max(box.width, box.height) / (1 shl level) > WORKING_SIZE * 1.3f) level++
        val size = 1 shl level
        val whole = scene.picture(level)
        val inner = Bounds(box.left / size, box.top / size, box.right / size, box.bottom / size)
        if (inner.width < 7 || inner.height < 7) return null
        val margin = max(5, max(inner.width, inner.height) * 18 / 100)
        val area = Bounds(
            max(0, inner.left - margin), max(0, inner.top - margin), min(whole.width, inner.right + margin), min(whole.height, inner.bottom + margin),
        )
        val p = whole.cut(area)
        val w = p.width
        val h = p.height
        val o = Outline.of(p) ?: return null
        fun inBox(i: Int, slack: Int = 0): Boolean {
            val x = i % w + area.left; val y = i / w + area.top
            return x >= inner.left - slack && x < inner.right + slack && y >= inner.top - slack && y < inner.bottom + slack
        }
        val runsOff = HashSet<Int>()
        for (y in 0 until h) for (x in 0 until w) if (x <= 1 || y <= 1 || x >= w - 2 || y >= h - 2) runsOff += o.part[y * w + x]

        // An outline that reaches well past the drawn box belongs to whatever the symbol sits on. A small overshoot is just the finger.
        val parts = o.ridge.groupBy { o.part[it] }
        val slackX = max(4f, inner.width * 0.09f)
        val slackY = max(4f, inner.height * 0.09f)
        val clean = parts.filter { (id, pixels) ->
            id !in runsOff && pixels.count { inBox(it) } >= 0.4f * pixels.size &&
                pixels.minOf { it % w } + area.left >= inner.left - slackX && pixels.maxOf { it % w } + area.left < inner.right + slackX &&
                pixels.minOf { it / w } + area.top >= inner.top - slackY && pixels.maxOf { it / w } + area.top < inner.bottom + slackY
        }
        fun covers(l: List<Int>, share: Float) = l.size >= Symbol.MIN_POINTS &&
            (l.maxOf { it % w } - l.minOf { it % w } >= share * inner.width || l.maxOf { it / w } - l.minOf { it / w } >= share * inner.height)
        val drawn = o.ridge.filter { inBox(it, slack = 2) }
        val guess = clean.values.flatten().let { if (covers(it, 0.4f)) it else (it + drawn).distinct() }
        if (guess.size < Symbol.MIN_POINTS) return null

        val map = scene.edges(level)

        /** Places that resemble a guess at the symbol, other than the one the user pointed at. */
        suspend fun elsewhere(symbol: Symbol): List<Hit> {
            val hits = search(scene, symbol, level, 1f, null).filter { hit ->
                hit.outline >= 0.5f && (abs(hit.x - area.left - symbol.centerX) > symbol.width / 2 || abs(hit.y - area.top - symbol.centerY) > symbol.height / 2)
            }.sortedByDescending { it.outline }
            return hits.filter { it.outline >= 0.85f * hits[0].outline }.take(10)
        }

        val candidates = (drawn + clean.values.flatten()).distinct()

        /** What the places found have in common with the one the user pointed at: outline pixels and colored pixels. */
        fun shared(symbol: Symbol, hits: List<Hit>): Pair<List<Int>, List<Int>> {
            val need = max(2, (hits.size * 7 + 9) / 10)
            fun place(i: Int) = (i % w - symbol.centerX) to (i / w - symbol.centerY)
            // Areas that show the same color everywhere are either the symbol or the screen behind all the boxes.
            // The latter reaches the edge of the area looked at.
            val same = BooleanArray(w * h) { i -> place(i).let { (px, py) -> hits.count { hit -> colorAt(whole, hit, px, py, p.pixels[i]) < 40f } >= need } }
            val outer = reachable(p, same)
            fun own(i: Int): Boolean {
                val x = i % w; val y = i / w
                for (dy in -1..1) for (dx in -1..1) if (abs(dx) + abs(dy) < 2) {
                    val nx = x + dx; val ny = y + dy
                    if (nx in 0 until w && ny in 0 until h) { val j = ny * w + nx; if (same[j] && !outer[j] && colorDistance(p.pixels[j], p.pixels[i]) < 40f) return true }
                }
                return false
            }
            // The symbol's outline runs the same way everywhere, and one side of it always has the symbol's color.
            // The edge of a box may line up by chance, but its colors change from box to box.
            val directed = candidates.filter { i ->
                val (px, py) = place(i)
                hits.count { agreement(map, it, px, py, o.cos2(i), o.sin2(i)) >= 0.75f } >= need
            }
            val common = withoutSpecks(directed.filter { own(o.beside(it, 1)) || own(o.beside(it, -1)) }, w)
                .let { if (covers(it, 0.25f)) it else withoutSpecks(directed.filter { i -> same[o.beside(i, 1)] || same[o.beside(i, -1)] }, w) }
            if (!covers(common, 0.25f)) return emptyList<Int>() to emptyList()

            val near = BooleanArray(w * h)
            for (i in common) for (dy in -2..2) for (dx in -2..2) { val x = i % w + dx; val y = i / w + dy; if (x in 0 until w && y in 0 until h) near[y * w + x] = true }
            val back = background(p, common, near)
            val spanX = common.minOf { it % w }..common.maxOf { it % w }
            val spanY = common.minOf { it / w }..common.maxOf { it / w }
            return common to (0 until w * h).filter { it % w in spanX && it / w in spanY && o.part[it] == 0 && same[it] && !outer[it] && colorDistance(p.pixels[it], back) > 45f }
        }

        /**
         * Adds back pieces that the other places lack. If a connected outline matches only in part, those places hold a
         * different symbol that merely looks alike, and trimming to the common part would make the two indistinguishable.
         */
        fun complete(common: List<Int>, ink: List<Int>): List<Int> {
            val palette = ArrayList<Int>()
            for (i in ink) if (palette.size < 6 && palette.none { colorDistance(it, p.pixels[i]) < 45f }) palette += p.pixels[i]
            fun touchesInk(i: Int): Boolean {
                for (dy in -2..2) for (dx in -2..2) {
                    val x = i % w + dx; val y = i / w + dy
                    if (x in 0 until w && y in 0 until h && palette.any { colorDistance(it, p.pixels[y * w + x]) < 30f }) return true
                }
                return false
            }
            val kept = common.toHashSet()
            return common + clean.values.flatMap { part ->
                val missing = part.filter { it !in kept }
                val own = missing.filter(::touchesInk)
                if (part.size - missing.size >= 0.35f * part.size && own.size > 0.2f * part.size) own else emptyList()
            }
        }

        // Start from whichever connected outline leads to the most in common, then repeat with the better picture of the symbol.
        var chosen = guess
        var ink: List<Int> = emptyList()
        var learned = 0f
        val seeds = parts.values.map { part -> part.filter { inBox(it, slack = 2) } }.filter { covers(it, 0.25f) && it.size != guess.size }.sortedByDescending { it.size }.take(6)
        for (seed in listOf(guess) + seeds) {
            val symbol = Symbol.of(p, o, seed)
            val hits = elsewhere(symbol)
            if (hits.size < 2) continue
            val (common, color) = shared(symbol, hits)
            val worth = common.size * min(hits.size, 8) / 8f
            if (worth > learned * 1.1f) { learned = worth; chosen = complete(common, color); ink = color }
        }
        if (learned > 0f) repeat(2) {
            val symbol = Symbol.of(p, o, chosen)
            val hits = elsewhere(symbol)
            if (hits.size < 2) return@repeat
            val (common, color) = shared(symbol, hits)
            if (common.isEmpty()) return@repeat
            chosen = complete(common, color)
            ink = color
        }

        // If most boxes happen to share a ring or frame, it survives the comparison. Drop it when more places match without it.
        suspend fun sure(pixels: List<Int>) = Symbol.of(p, o, pixels).let { symbol -> search(scene, symbol, level, 1f, null).count { it.score >= 0.85f } }
        if (learned > 0f) {
            for (ring in clusters(chosen, w).sortedByDescending { it.size }) {
                val rest = chosen.filter { it !in ring.toHashSet() }
                if (!covers(rest, 0.25f) || !encloses(ring, rest, w)) continue
                val now = sure(chosen)
                if (sure(rest) >= now + max(2, now / 5)) chosen = rest
            }
        }

        // Keep a little room around the symbol, so its outline and nearby background can be sampled later.
        val left = max(0, chosen.minOf { it % w } - 4); val right = min(w, chosen.maxOf { it % w } + 5)
        val top = max(0, chosen.minOf { it / w } - 4); val bottom = min(h, chosen.maxOf { it / w } + 5)
        val bounds = Bounds((area.left + left) * size, (area.top + top) * size, (area.left + right) * size, (area.top + bottom) * size)
        val crop = scene.picture(0).cut(bounds)
        val marks = ByteArray(crop.width * crop.height)
        fun mark(i: Int, spread: Int, value: Int) {
            val x = (i % w - left) * size; val y = (i / w - top) * size
            for (yy in max(0, y - spread)..min(crop.height - 1, y + size - 1 + spread)) for (xx in max(0, x - spread)..min(crop.width - 1, x + size - 1 + spread)) {
                val at = yy * crop.width + xx
                marks[at] = (marks[at].toInt() or value).toByte()
            }
        }
        for (i in chosen) mark(i, 1, Symbol.OUTLINE)
        for (i in ink) if (i % w in left until right && i / w in top until bottom) mark(i, 0, Symbol.INK)
        return SymbolTemplate(crop, marks).takeIf { it.usable }?.let { Cutout(bounds, it) }
    }

    /** Groups pixels that lie within two pixels of each other. */
    private fun clusters(pixels: List<Int>, w: Int): List<List<Int>> {
        val left = pixels.toHashSet()
        val out = ArrayList<List<Int>>()
        for (start in pixels) {
            if (!left.remove(start)) continue
            val group = arrayListOf(start)
            var at = 0
            while (at < group.size) {
                val i = group[at++]
                for (dy in -2..2) for (dx in -2..2) {
                    val x = i % w + dx
                    if (x in 0 until w) { val j = i + dy * w + dx; if (left.remove(j)) group += j }
                }
            }
            out += group
        }
        return out
    }

    /** Drops isolated bits of outline that are too small to be a piece of the symbol. */
    private fun withoutSpecks(pixels: List<Int>, w: Int): List<Int> = clusters(pixels, w).filter { it.size >= max(6, pixels.size / 25) }.flatten()

    private fun encloses(ring: List<Int>, rest: List<Int>, w: Int) =
        ring.minOf { it % w } <= rest.minOf { it % w } && ring.maxOf { it % w } >= rest.maxOf { it % w } &&
            ring.minOf { it / w } <= rest.minOf { it / w } && ring.maxOf { it / w } >= rest.maxOf { it / w }

    /** Pixels connected to the picture's edge through [member] pixels of gradually changing color. */
    private fun reachable(p: Picture, member: BooleanArray): BooleanArray {
        val w = p.width
        val h = p.height
        val out = BooleanArray(w * h)
        val stack = ArrayDeque<Int>()
        fun visit(x: Int, y: Int, from: Int) {
            val i = y * w + x
            if (!out[i] && member[i] && (from < 0 || colorDistance(p.pixels[i], p.pixels[from]) < 24f)) { out[i] = true; stack.addLast(i) }
        }
        for (x in 0 until w) { visit(x, 0, -1); visit(x, h - 1, -1) }
        for (y in 0 until h) { visit(0, y, -1); visit(w - 1, y, -1) }
        while (stack.isNotEmpty()) {
            val i = stack.removeLast(); val x = i % w; val y = i / w
            if (x > 0) visit(x - 1, y, i)
            if (x < w - 1) visit(x + 1, y, i)
            if (y > 0) visit(x, y - 1, i)
            if (y < h - 1) visit(x, y + 1, i)
        }
        return out
    }

    /** The color most common just outside the given outline pixels. */
    private fun background(p: Picture, outline: List<Int>, near: BooleanArray): Int {
        val w = p.width
        val left = outline.minOf { it % w }; val right = outline.maxOf { it % w }
        val top = outline.minOf { it / w }; val bottom = outline.maxOf { it / w }
        // Walk in from each side until the symbol is reached; what was crossed last lies outside it.
        val seen = ArrayList<Int>()
        fun last(indices: Sequence<Int>) { var before = -1; for (i in indices) { if (near[i]) { if (before >= 0) seen += p.pixels[before]; return }; before = i } }
        for (y in top..bottom) {
            last((0 until w).asSequence().map { y * w + it })
            last((w - 1 downTo 0).asSequence().map { y * w + it })
        }
        for (x in left..right) {
            last((0 until p.height).asSequence().map { it * w + x })
            last((p.height - 1 downTo 0).asSequence().map { it * w + x })
        }
        if (seen.isEmpty()) return 0
        fun median(shift: Int) = seen.map { it shr shift and 0xFF }.sorted()[seen.size / 2]
        return (median(16) shl 16) or (median(8) shl 8) or median(0)
    }

    /** How far the scene's color at a match is from the one expected there, ignoring errors of a single pixel in position. */
    private fun colorAt(p: Picture, h: Hit, px: Float, py: Float, expected: Int): Float {
        val x = h.mapX(px, py)
        val y = h.mapY(px, py)
        var d = 255f
        for (ny in max(0, y - 1)..min(p.height - 1, y + 1)) for (nx in max(0, x - 1)..min(p.width - 1, x + 1)) {
            d = min(d, colorDistance(p.pixels[ny * p.width + nx], expected))
        }
        return d
    }

    /** How well the scene agrees with one outline pixel of the symbol at a match, allowing for one pixel of error. */
    private fun agreement(m: EdgeMap, h: Hit, px: Float, py: Float, c: Float, s: Float): Float {
        val a = h.turn * PI.toFloat() / 180
        val c2 = cos(2 * a); val s2 = sin(2 * a)
        val tc = c * c2 - s * s2
        val ts = c * s2 + s * c2
        val x = h.mapX(px, py)
        val y = h.mapY(px, py)
        var best = 0f
        for (ny in max(0, y - 1)..min(m.height - 1, y + 1)) for (nx in max(0, x - 1)..min(m.width - 1, x + 1)) {
            val j = (ny * m.width + nx) * 2
            best = max(best, (tc * m.v[j] + ts * m.v[j + 1]) / 127f)
        }
        return best
    }
}
