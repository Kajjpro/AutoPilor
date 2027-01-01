package com.autopilot.core.detect

import com.autopilot.core.model.Bounds
import com.autopilot.core.model.RelRect
import kotlin.math.abs

/** One element from the accessibility tree, in screen pixels. */
data class UiNode(
    val text: String? = null,
    val contentDescription: String? = null,
    val viewId: String? = null,
    val className: String? = null,
    val bounds: Bounds,
    val clickable: Boolean = false,
    /** False when this element or any ancestor is disabled. */
    val enabled: Boolean = true,
    val editable: Boolean = false,
    val password: Boolean = false,
) {
    val label: String? get() = text?.takeIf { it.isNotBlank() } ?: contentDescription?.takeIf { it.isNotBlank() }
}

/** Coarse brightness grid used to tell whether two frames differ, without comparing every pixel. */
class FrameSignature(val cols: Int, val rows: Int, private val luma: IntArray) {
    init { require(luma.size == cols * rows) }

    /** Fraction of cells that differ noticeably. The status bar row is ignored: its clock is not a screen change. */
    fun changeFrom(other: FrameSignature): Float {
        if (cols != other.cols || rows != other.rows) return 1f
        val skip = cols * STATUS_ROWS
        if (luma.size <= skip) return 0f
        var changed = 0
        var compared = 0
        for (i in skip until luma.size) {
            if (luma[i] == MASKED || other.luma[i] == MASKED) continue
            compared++
            if (abs(luma[i] - other.luma[i]) > CELL_THRESHOLD) changed++
        }
        return if (compared == 0) 0f else changed.toFloat() / compared
    }

    /** True for frames blanked by a secure window. */
    val isBlack: Boolean get() = luma.all { it <= 2 }

    companion object {
        const val COLS = 32
        const val ROWS = 64
        private const val STATUS_ROWS = 3
        private const val CELL_THRESHOLD = 5

        private const val MASKED = -1

        /**
         * Averages a sparse sample of pixels per cell. Cells touching [mask] are left out of comparisons;
         * AutoPilot's own floating controls go there so their updates never look like app activity.
         */
        fun sample(width: Int, height: Int, mask: Bounds? = null, lumaAt: (x: Int, y: Int) -> Int): FrameSignature {
            val out = IntArray(COLS * ROWS)
            for (r in 0 until ROWS) for (c in 0 until COLS) {
                if (mask != null && mask.left * COLS < (c + 1) * width && mask.right * COLS > c * width &&
                    mask.top * ROWS < (r + 1) * height && mask.bottom * ROWS > r * height
                ) {
                    out[r * COLS + c] = MASKED
                    continue
                }
                var sum = 0
                for (sy in 0 until SAMPLES) for (sx in 0 until SAMPLES) {
                    val x = ((c + (sx + 0.5f) / SAMPLES) * width / COLS).toInt().coerceIn(0, width - 1)
                    val y = ((r + (sy + 0.5f) / SAMPLES) * height / ROWS).toInt().coerceIn(0, height - 1)
                    sum += lumaAt(x, y)
                }
                out[r * COLS + c] = sum / (SAMPLES * SAMPLES)
            }
            return FrameSignature(COLS, ROWS, out)
        }

        private const val SAMPLES = 5
    }
}

/** A captured frame. The pixels stay in the platform layer; recognizers there know how to read them. */
interface ScreenFrame {
    val id: Long
    val width: Int
    val height: Int
    val signature: FrameSignature
}

data class ScreenSnapshot(
    val timeMs: Long,
    val packageName: String?,
    val width: Int,
    val height: Int,
    val nodes: List<UiNode>,
    val frame: ScreenFrame? = null,
    val locked: Boolean = false,
) {
    private val structure: Set<List<Any?>> by lazy {
        nodes.mapTo(HashSet()) {
            listOf(it.text, it.contentDescription, it.viewId, it.className, it.enabled, it.bounds.centerX / 16, it.bounds.centerY / 16)
        }
    }

    /** 0 = identical, 1 = completely different. Combines pixels and structure so either alone is enough. */
    fun changeFrom(before: ScreenSnapshot): Float {
        if (packageName != before.packageName) return 1f
        val a = structure
        val b = before.structure
        val union = a.size + b.size - a.count { it in b }
        val structural = if (union == 0) 0f else 1f - a.count { it in b }.toFloat() / union
        val visual = if (frame != null && before.frame != null) frame.signature.changeFrom(before.frame.signature) else 0f
        return maxOf(structural, visual)
    }
}

enum class DetectionSource(val label: String) { TEXT("text"), VIEW_ID("view id"), OCR("OCR"), IMAGE("image match"), FIXED("fixed point") }

/** Where an element was found, in screen pixels. */
data class Detection(val bounds: Bounds, val confidence: Float, val source: DetectionSource, val label: String)

data class ImageMatch(val bounds: Bounds, val score: Float)

/** Locates a saved template in a frame. Results are in frame pixels, best first. */
fun interface ImageMatcher {
    suspend fun find(frame: ScreenFrame, templateId: String, region: RelRect?): List<ImageMatch>
}

data class TextWord(val text: String, val bounds: Bounds)
data class TextLine(val words: List<TextWord>, val confidence: Float) {
    val text: String get() = words.joinToString(" ") { it.text }
    val bounds: Bounds get() = words.map { it.bounds }.reduce(Bounds::union)
}

fun interface TextRecognizer {
    suspend fun recognize(frame: ScreenFrame): List<TextLine>
}
