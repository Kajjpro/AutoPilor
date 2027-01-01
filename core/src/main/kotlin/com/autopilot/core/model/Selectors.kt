package com.autopilot.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** A point expressed as a fraction (0..1) of the screen, so workflows survive resolution changes. */
@Serializable
data class RelPoint(val x: Float, val y: Float)

/** A rectangle expressed as fractions (0..1) of the screen. */
@Serializable
data class RelRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun toPixels(width: Int, height: Int) = Bounds(
        (left * width).toInt(), (top * height).toInt(), (right * width).toInt(), (bottom * height).toInt(),
    )
}

/** Integer pixel rectangle. */
@Serializable
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
    fun union(o: Bounds) = Bounds(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))
    fun scaled(sx: Float, sy: Float) =
        Bounds((left * sx).toInt(), (top * sy).toInt(), (right * sx).toInt(), (bottom * sy).toInt())
}

@Serializable
enum class TextMatch { EXACT, CONTAINS, FUZZY }

/** Something on screen that a step can look for or act on. */
@Serializable
sealed interface Selector {
    /** Overrides the workflow-wide confidence threshold when set. */
    val minConfidence: Float?

    /** Visible text or content description; falls back to on-device OCR when [useOcr] is set. */
    @Serializable
    @SerialName("text")
    data class Text(
        val query: String,
        val match: TextMatch = TextMatch.CONTAINS,
        val useOcr: Boolean = true,
        val occurrence: Int = 0,
        val region: RelRect? = null,
        override val minConfidence: Float? = null,
    ) : Selector

    /** Android view id, e.g. `com.example:id/submit`. */
    @Serializable
    @SerialName("view_id")
    data class ViewId(
        val id: String,
        val occurrence: Int = 0,
        override val minConfidence: Float? = null,
    ) : Selector

    /**
     * A cropped screenshot. Normally the whole picture has to match; with [anyBackground] only the symbol in it does,
     * whatever shape or color is behind it.
     */
    @Serializable
    @SerialName("image")
    data class Image(
        val templateId: String,
        val templateName: String = "",
        val occurrence: Int = 0,
        val region: RelRect? = null,
        override val minConfidence: Float? = null,
        val anyBackground: Boolean = false,
    ) : Selector

    /** A fixed position. No recognition is involved, so there is no confidence to check. */
    @Serializable
    @SerialName("point")
    data class Point(val x: Float, val y: Float) : Selector {
        override val minConfidence: Float? get() = null
    }
}

fun Selector.describe(): String = when (this) {
    is Selector.Text -> "“$query”"
    is Selector.ViewId -> id.substringAfter(":id/")
    is Selector.Image -> "image “${templateName.ifBlank { "unnamed" }}”"
    is Selector.Point -> "point ${(x * 100).roundToInt()}%, ${(y * 100).roundToInt()}%"
}

@Serializable
sealed interface Condition {
    @Serializable
    @SerialName("visible")
    data class ElementVisible(val target: Selector) : Condition

    @Serializable
    @SerialName("gone")
    data class ElementGone(val target: Selector) : Condition

    @Serializable
    @SerialName("foreground_app")
    data class ForegroundApp(val packageName: String) : Condition

    /** The screen differs from what it was just before the action by at least [minChange] (0..1). */
    @Serializable
    @SerialName("screen_changed")
    data class ScreenChanged(val minChange: Float = 0.005f) : Condition
}

fun Condition.describe(): String = when (this) {
    is Condition.ElementVisible -> "${target.describe()} is visible"
    is Condition.ElementGone -> "${target.describe()} is gone"
    is Condition.ForegroundApp -> "$packageName is open"
    is Condition.ScreenChanged -> "the screen changes"
}

fun Condition.targetOrNull(): Selector? = when (this) {
    is Condition.ElementVisible -> target
    is Condition.ElementGone -> target
    else -> null
}
