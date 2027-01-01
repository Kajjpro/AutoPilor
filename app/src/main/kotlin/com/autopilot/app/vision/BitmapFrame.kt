package com.autopilot.app.vision

import android.graphics.Bitmap
import com.autopilot.core.detect.FrameSignature
import com.autopilot.core.detect.ScreenFrame
import com.autopilot.core.model.Bounds

class BitmapFrame(override val id: Long, val bitmap: Bitmap, private val mask: Bounds?) : ScreenFrame {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height
    override val signature: FrameSignature by lazy {
        val w = width
        val pixels = IntArray(w * height)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, height)
        FrameSignature.sample(w, height, mask) { x, y ->
            val p = pixels[y * w + x]
            ((p shr 16 and 0xFF) * 77 + (p shr 8 and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
        }
    }
}
