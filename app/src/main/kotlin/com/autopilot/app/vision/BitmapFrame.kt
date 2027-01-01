package com.autopilot.app.vision

import android.graphics.Bitmap
import com.autopilot.core.detect.FrameSignature
import com.autopilot.core.detect.Picture
import com.autopilot.core.detect.ScreenFrame
import com.autopilot.core.detect.SymbolScene
import com.autopilot.core.model.Bounds

class BitmapFrame(override val id: Long, val bitmap: Bitmap, private val mask: Bounds?) : ScreenFrame {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height
    private val picture by lazy { bitmap.toPicture() }
    /** Kept with the frame, so several searches of the same picture share the preparation. */
    val scene: SymbolScene by lazy { SymbolScene(picture) }
    override val signature: FrameSignature by lazy {
        val pixels = picture.pixels
        FrameSignature.sample(width, height, mask) { x, y ->
            val p = pixels[y * width + x]
            ((p shr 16 and 0xFF) * 77 + (p shr 8 and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
        }
    }
}

fun Bitmap.toPicture() = Picture(width, height, IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) })
