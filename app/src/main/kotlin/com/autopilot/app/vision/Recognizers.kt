package com.autopilot.app.vision

import android.graphics.Bitmap
import com.autopilot.app.data.TemplateStore
import com.autopilot.core.detect.ImageMatch
import com.autopilot.core.detect.ImageMatcher
import com.autopilot.core.detect.ScreenFrame
import com.autopilot.core.detect.SymbolMatcher
import com.autopilot.core.detect.SymbolTemplate
import com.autopilot.core.detect.TextLine
import com.autopilot.core.detect.TextRecognizer
import com.autopilot.core.detect.TextWord
import com.autopilot.core.model.Bounds
import com.autopilot.core.model.Selector
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import kotlin.coroutines.resume

object OpenCv {
    /** Loads the native library once. False means image matching is unavailable on this device. */
    val ready: Boolean by lazy { OpenCVLoader.initLocal() }

    fun rgb(bitmap: Bitmap): Mat {
        val rgba = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        return Mat().also { Imgproc.cvtColor(rgba, it, Imgproc.COLOR_RGBA2RGB); rgba.release() }
    }

    /** True when the picture has enough detail to be recognized reliably. */
    fun hasDetail(bitmap: Bitmap): Boolean {
        if (!ready) return false
        val m = rgb(bitmap)
        return (TemplateMatcher.detail(m) >= TemplateMatcher.MIN_DETAIL).also { m.release() }
    }
}

/** Finds saved pictures: as a whole with OpenCV, or just the symbol in them with [SymbolMatcher]. */
class SavedImageMatcher(private val templates: TemplateStore) : ImageMatcher {
    private class Loaded(val bitmap: Bitmap, val frameShortSide: Int, marks: ByteArray?) {
        val mat: Mat by lazy { OpenCv.rgb(bitmap) }
        val symbol by lazy { SymbolTemplate(bitmap.toPicture(), marks) }
    }

    private val cache = HashMap<String, Loaded>()
    private var frameId = -1L
    private var frameMat: Mat? = null

    override suspend fun find(frame: ScreenFrame, target: Selector.Image): List<ImageMatch> {
        if (frame !is BitmapFrame) return emptyList()
        return withContext(Dispatchers.Default) {
            val template = cache[target.templateId] ?: load(target.templateId)?.also { cache[target.templateId] = it } ?: return@withContext emptyList()
            // Compare short sides so a rotated screen still gets the right scale.
            val scale = minOf(frame.width, frame.height).toDouble() / template.frameShortSide
            val region = target.region?.toPixels(frame.width, frame.height)
            when {
                target.anyBackground -> SymbolMatcher.find(frame.scene, template.symbol, scale.toFloat(), region)
                OpenCv.ready -> TemplateMatcher.match(mat(frame), template.mat, scale, region)
                else -> emptyList()
            }
        }
    }

    private fun mat(frame: BitmapFrame) = frameMat?.takeIf { frameId == frame.id } ?: OpenCv.rgb(frame.bitmap).also {
        frameMat?.release()
        frameMat = it
        frameId = frame.id
    }

    private fun load(id: String): Loaded? {
        val info = templates.get(id) ?: return null
        val bitmap = templates.bitmap(id) ?: return null
        return Loaded(bitmap, info.frameShortSide, templates.marks(id)?.takeIf { it.size == bitmap.width * bitmap.height })
    }
}

/** On-device OCR. The bundled model reads Latin script; other scripts are still found through the accessibility tree. */
class MlKitTextRecognizer : TextRecognizer {
    private val client by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    override suspend fun recognize(frame: ScreenFrame): List<TextLine> {
        if (frame !is BitmapFrame) return emptyList()
        return suspendCancellableCoroutine { cont ->
            client.process(InputImage.fromBitmap(frame.bitmap, 0))
                .addOnSuccessListener { result ->
                    val lines = result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                        val words = line.elements.mapNotNull { e ->
                            e.boundingBox?.let { TextWord(e.text, Bounds(it.left, it.top, it.right, it.bottom)) }
                        }
                        if (words.isEmpty()) null else TextLine(words, line.confidence)
                    }
                    if (cont.isActive) cont.resume(lines)
                }
                // One unreadable frame is not fatal; the engine looks again on the next one.
                .addOnFailureListener { if (cont.isActive) cont.resume(emptyList()) }
        }
    }
}
