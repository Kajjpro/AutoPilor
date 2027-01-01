package com.autopilot.app.vision

import com.autopilot.core.detect.ImageMatch
import com.autopilot.core.model.Bounds
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Finds a template in a frame with normalized cross-correlation.
 *
 * Correlation alone ignores overall color and brightness, so a greyed-out button would match an active one.
 * Each candidate is therefore also checked against the template's average color and its outlines.
 */
object TemplateMatcher {
    private val SCALES = doubleArrayOf(1.0, 0.95, 1.05, 0.9, 1.1)
    private const val GOOD_ENOUGH = 0.92f
    private const val MAX_MATCHES = 12
    private const val MIN_SIDE = 8
    private const val HALF_SIZE_FROM = 48
    private const val EDGE_OK = 0.6

    /** Brightness variation below this means there is nothing to lock onto, such as a plain color. */
    const val MIN_DETAIL = 6.0

    fun detail(rgb: Mat): Double {
        val gray = gray(rgb)
        val mean = MatOfDouble()
        val dev = MatOfDouble()
        Core.meanStdDev(gray, mean, dev)
        return dev.toArray()[0].also { gray.release(); mean.release(); dev.release() }
    }

    /**
     * @param frame and [template] are RGB.
     * @param baseScale expected size ratio between this frame and the one the template was cut from.
     * @return matches in frame pixels, best first.
     */
    fun match(frame: Mat, template: Mat, baseScale: Double = 1.0, region: Bounds? = null): List<ImageMatch> {
        val area = Rect(
            (region?.left ?: 0).coerceIn(0, frame.cols()), (region?.top ?: 0).coerceIn(0, frame.rows()), 0, 0,
        ).apply {
            width = (region?.right ?: frame.cols()).coerceIn(x, frame.cols()) - x
            height = (region?.bottom ?: frame.rows()).coerceIn(y, frame.rows()) - y
        }
        if (area.width < MIN_SIDE || area.height < MIN_SIDE) return emptyList()

        val scene = frame.submat(area)
        val sceneGray = gray(scene)
        val sceneHalf = Mat()
        Imgproc.pyrDown(sceneGray, sceneHalf)
        var best: List<ImageMatch> = emptyList()
        try {
            for (s in SCALES) {
                val size = Size((template.cols() * baseScale * s).roundToInt().toDouble(), (template.rows() * baseScale * s).roundToInt().toDouble())
                if (min(size.width, size.height) < MIN_SIDE || size.width > area.width || size.height > area.height) continue
                val scaled = Mat()
                Imgproc.resize(template, scaled, size, 0.0, 0.0, if (baseScale * s < 1) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
                val found = matchAt(scene, sceneGray, sceneHalf, scaled)
                scaled.release()
                if ((found.firstOrNull()?.score ?: 0f) > (best.firstOrNull()?.score ?: 0f)) best = found
                if ((best.firstOrNull()?.score ?: 0f) >= GOOD_ENOUGH) break
            }
        } finally {
            sceneGray.release(); sceneHalf.release(); scene.release()
        }
        return best.map { m ->
            val b = m.bounds
            m.copy(bounds = Bounds(b.left + area.x, b.top + area.y, b.right + area.x, b.bottom + area.y))
        }
    }

    private fun matchAt(scene: Mat, sceneGray: Mat, sceneHalf: Mat, template: Mat): List<ImageMatch> {
        val tplGray = gray(template)
        val w = template.cols()
        val h = template.rows()
        val coarse = min(w, h) >= HALF_SIZE_FROM
        val result = Mat()
        try {
            // Large templates are located at half size first; that is roughly 16 times less work.
            if (coarse) {
                val tplHalf = Mat()
                Imgproc.pyrDown(tplGray, tplHalf)
                Imgproc.matchTemplate(sceneHalf, tplHalf, result, Imgproc.TM_CCOEFF_NORMED)
                tplHalf.release()
            } else {
                Imgproc.matchTemplate(sceneGray, tplGray, result, Imgproc.TM_CCOEFF_NORMED)
            }
            val step = if (coarse) 2 else 1
            val out = ArrayList<ImageMatch>()
            var top = 0.0
            while (out.size < MAX_MATCHES) {
                val peak = Core.minMaxLoc(result)
                if (!peak.maxVal.isFinite() || peak.maxVal < 0.2 || peak.maxVal < top - 0.25) break
                top = max(top, peak.maxVal)
                var x = peak.maxLoc.x.toInt() * step
                var y = peak.maxLoc.y.toInt() * step
                var score = peak.maxVal
                if (coarse) refine(sceneGray, tplGray, x, y)?.let { (rx, ry, rs) -> x = rx; y = ry; score = rs }
                x = x.coerceIn(0, scene.cols() - w)
                y = y.coerceIn(0, scene.rows() - h)
                val at = Rect(x, y, w, h)
                val final = (score * colorAgreement(scene, template, at) * edgeAgreement(sceneGray, tplGray, at)).coerceIn(0.0, 1.0)
                out += ImageMatch(Bounds(x, y, x + w, y + h), final.toFloat())
                // Blank out this peak's neighborhood so the next one is a different element.
                val px = peak.maxLoc.x
                val py = peak.maxLoc.y
                Imgproc.rectangle(
                    result, Point(px - w / (2.0 * step), py - h / (2.0 * step)), Point(px + w / (2.0 * step), py + h / (2.0 * step)),
                    Scalar(-1.0), -1,
                )
            }
            return out.sortedByDescending { it.score }
        } finally {
            tplGray.release(); result.release()
        }
    }

    private fun refine(scene: Mat, template: Mat, x: Int, y: Int): Triple<Int, Int, Double>? {
        val pad = 4
        val left = (x - pad).coerceAtLeast(0)
        val top = (y - pad).coerceAtLeast(0)
        val right = (x + template.cols() + pad).coerceAtMost(scene.cols())
        val bottom = (y + template.rows() + pad).coerceAtMost(scene.rows())
        if (right - left < template.cols() || bottom - top < template.rows()) return null
        val window = scene.submat(Rect(left, top, right - left, bottom - top))
        val result = Mat()
        Imgproc.matchTemplate(window, template, result, Imgproc.TM_CCOEFF_NORMED)
        val p = Core.minMaxLoc(result)
        window.release(); result.release()
        return Triple(left + p.maxLoc.x.toInt(), top + p.maxLoc.y.toInt(), p.maxVal)
    }

    /** 1 when average colors are about the same, falling toward 0 as they diverge. */
    private fun colorAgreement(scene: Mat, template: Mat, at: Rect): Double {
        val patch = scene.submat(at)
        val a = Core.mean(patch).`val`
        val b = Core.mean(template).`val`
        patch.release()
        val distance = sqrt((0..2).sumOf { (a[it] - b[it]) * (a[it] - b[it]) })
        return 1.0 - ((distance - 20) / 220).coerceIn(0.0, 1.0)
    }

    /**
     * Compares outlines, which tells a coin from any other round yellow spot. Real matches score well above
     * [EDGE_OK] even after scaling or compression, so they are left untouched.
     */
    private fun edgeAgreement(sceneGray: Mat, tplGray: Mat, at: Rect): Double {
        val patch = sceneGray.submat(at)
        val a = edges(patch)
        val b = edges(tplGray)
        val result = Mat()
        Imgproc.matchTemplate(a, b, result, Imgproc.TM_CCOEFF_NORMED)
        val similarity = Core.minMaxLoc(result).maxVal
        listOf(patch, a, b, result).forEach { it.release() }
        return if (similarity.isFinite()) 1.0 - (EDGE_OK - similarity).coerceIn(0.0, EDGE_OK) else 1.0
    }

    private fun edges(gray: Mat): Mat {
        val dx = Mat()
        val dy = Mat()
        Imgproc.Sobel(gray, dx, CvType.CV_32F, 1, 0)
        Imgproc.Sobel(gray, dy, CvType.CV_32F, 0, 1)
        val magnitude = Mat()
        Core.magnitude(dx, dy, magnitude)
        // A slight blur tolerates outlines that are a pixel off.
        Imgproc.GaussianBlur(magnitude, magnitude, Size(5.0, 5.0), 0.0)
        dx.release(); dy.release()
        return magnitude
    }

    private fun gray(rgb: Mat) = Mat().also { Imgproc.cvtColor(rgb, it, Imgproc.COLOR_RGB2GRAY) }
}
