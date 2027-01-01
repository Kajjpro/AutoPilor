package com.autopilot.app.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.WindowManager
import com.autopilot.app.vision.BitmapFrame
import com.autopilot.core.model.Bounds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Full display size in the current rotation. */
@Suppress("DEPRECATION")
fun displaySize(context: Context): Point {
    val wm = context.getSystemService(WindowManager::class.java)
    return if (Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds.let { Point(it.width(), it.height()) }
    else Point().also { wm.defaultDisplay.getRealSize(it) }
}

/**
 * Holds the MediaProjection session the user approved and hands out the newest frame on request.
 * Android only delivers a frame when something changes, so the newest image stays valid until replaced.
 */
class ScreenCapture(private val context: Context) {
    private val lock = Any()
    private val thread = HandlerThread("capture").apply { start() }
    private val handler = Handler(thread.looper)
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var pending: Image? = null
    private var frame: BitmapFrame? = null
    private var sourceSize = Point()
    private var nextId = 1L

    /** Screen area, in display pixels, covered by AutoPilot's own floating controls. */
    @Volatile var ownControls: () -> Bounds? = { null }

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    fun start(newProjection: MediaProjection, onEnded: () -> Unit) {
        stop()
        synchronized(lock) {
            projection = newProjection
            newProjection.registerCallback(object : MediaProjection.Callback() {
                // Also called when the user ends sharing from the system status bar.
                override fun onStop() {
                    if (synchronized(lock) { projection === newProjection }) {
                        release()
                        onEnded()
                    }
                }
            }, handler)
            sourceSize = displaySize(context)
            val r = newReader(sourceSize)
            display = newProjection.createVirtualDisplay(
                "AutoPilot", r.width, r.height, context.resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
            )
        }
        _active.value = true
    }

    fun stop() {
        val p = synchronized(lock) { projection }
        release()
        p?.stop()
    }

    private fun release() {
        synchronized(lock) {
            projection = null
            display?.release(); display = null
            pending?.close(); pending = null
            reader?.close(); reader = null
            frame = null
        }
        _active.value = false
    }

    /** The newest frame, or null when capture is off or has not produced one yet. */
    fun latest(): BitmapFrame? = synchronized(lock) {
        val d = display ?: return null
        val size = displaySize(context)
        if (size != sourceSize) {
            // Rotated or folded. A projection may only create one display, so resize the existing one.
            sourceSize = size
            pending?.close(); pending = null
            frame = null
            val old = reader
            val r = newReader(size)
            d.resize(r.width, r.height, context.resources.displayMetrics.densityDpi)
            d.surface = r.surface
            old?.close()
            return null
        }
        pending?.let { image ->
            frame = toFrame(image)
            image.close()
            pending = null
        }
        frame
    }

    private fun newReader(size: Point): ImageReader {
        // Recognition does not need full resolution, and smaller frames are much faster to search.
        val scale = minOf(1f, MAX_SHORT_SIDE / minOf(size.x, size.y).toFloat())
        val r = ImageReader.newInstance((size.x * scale).toInt(), (size.y * scale).toInt(), PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ source ->
            synchronized(lock) {
                if (source !== reader) return@synchronized
                val image = source.acquireLatestImage() ?: return@synchronized
                pending?.close()
                pending = image
            }
        }, handler)
        reader = r
        return r
    }

    private fun toFrame(image: Image): BitmapFrame {
        val plane = image.planes[0]
        val stride = plane.rowStride / plane.pixelStride
        val padded = Bitmap.createBitmap(stride, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        val bitmap = if (stride == image.width) padded
        else Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { padded.recycle() }

        // Cover our own controls. Otherwise OCR could read the step name in them and "find" it there.
        val mask = ownControls()?.scaled(image.width.toFloat() / sourceSize.x, image.height.toFloat() / sourceSize.y)
        if (mask != null && bitmap.isMutable) {
            Canvas(bitmap).drawRect(
                mask.left.toFloat(), mask.top.toFloat(), mask.right.toFloat(), mask.bottom.toFloat(),
                Paint().apply { color = 0xFF808080.toInt() },
            )
        }
        return BitmapFrame(nextId++, bitmap, mask)
    }

    private companion object { const val MAX_SHORT_SIDE = 720 }
}
