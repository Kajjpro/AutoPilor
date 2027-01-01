package com.autopilot.core.detect

import com.autopilot.core.model.Bounds
import com.autopilot.core.model.RelRect
import com.autopilot.core.model.Selector
import com.autopilot.core.model.TextMatch

/** [found] is null when nothing reached the threshold; [best] then says how close the nearest candidate came. */
data class LocateResult(val found: Detection?, val best: Float)

/**
 * Finds targets in a snapshot. The accessibility tree is tried first because it is exact and cheap;
 * OCR and template matching need a captured frame.
 */
class ElementLocator(private val images: ImageMatcher, private val ocr: TextRecognizer) {
    private var ocrFrameId: Long? = null
    private var ocrLines: List<TextLine> = emptyList()

    suspend fun locate(s: ScreenSnapshot, target: Selector, minConfidence: Float, requireEnabled: Boolean = false): LocateResult =
        when (target) {
            is Selector.Point -> {
                val x = (target.x * s.width).toInt().coerceIn(0, s.width - 1)
                val y = (target.y * s.height).toInt().coerceIn(0, s.height - 1)
                LocateResult(Detection(Bounds(x, y, x + 1, y + 1), 1f, DetectionSource.FIXED, "point"), 1f)
            }
            is Selector.ViewId -> pick(
                s.nodes.filter { it.viewId != null && idMatches(it.viewId, target.id) && (it.enabled || !requireEnabled) }
                    .map { Detection(it.bounds, 1f, DetectionSource.VIEW_ID, it.viewId.orEmpty()) },
                minConfidence, target.occurrence,
            )
            is Selector.Text -> locateText(s, target, minConfidence, requireEnabled)
            is Selector.Image -> {
                val frame = s.frame
                if (frame == null) LocateResult(null, 0f)
                else pick(
                    images.find(frame, target.templateId, target.region)
                        .map { Detection(it.bounds.toScreen(frame, s), it.score, DetectionSource.IMAGE, target.templateName) },
                    minConfidence, target.occurrence,
                )
            }
        }

    private suspend fun locateText(s: ScreenSnapshot, t: Selector.Text, min: Float, requireEnabled: Boolean): LocateResult {
        val region = t.region?.toPixels(s.width, s.height)
        val fromTree = s.nodes
            .filter { (it.enabled || !requireEnabled) && inRegion(it.bounds, region) }
            .mapNotNull { n ->
                val score = maxOf(
                    n.text?.let { TextScore.score(it, t.query, t.match) } ?: 0f,
                    n.contentDescription?.let { TextScore.score(it, t.query, t.match) } ?: 0f,
                )
                if (score > 0f) Detection(n.bounds, score, DetectionSource.TEXT, n.label.orEmpty()) else null
            }
        val tree = pick(dropContainers(fromTree), min, t.occurrence)
        if (tree.found != null) return tree

        // A matching but disabled element means "not ready yet"; OCR would read its label and tap it anyway.
        val disabledMatch = requireEnabled && s.nodes.any { n ->
            !n.enabled && inRegion(n.bounds, region) && n.label?.let { TextScore.score(it, t.query, t.match) >= min } == true
        }
        val frame = s.frame
        if (!t.useOcr || frame == null || disabledMatch) return tree

        if (ocrFrameId != frame.id) {
            ocrLines = ocr.recognize(frame)
            ocrFrameId = frame.id
        }
        val read = ocrLines.mapNotNull { bestInLine(it, t) }
            .map { it.copy(bounds = it.bounds.toScreen(frame, s)) }
            .filter { inRegion(it.bounds, region) }
        val fromOcr = pick(read, min, t.occurrence)
        return if (fromOcr.found != null || fromOcr.best > tree.best) fromOcr else tree
    }

    /** Returns only the matching words' bounds, so "OK" in a "Cancel   OK" line is tapped on OK, not in between. */
    private fun bestInLine(line: TextLine, t: Selector.Text): Detection? {
        if (line.words.isEmpty()) return null
        // Recognizer certainty nudges the score down without letting one noisy value veto a perfect read.
        val trust = 0.8f + 0.2f * line.confidence.coerceIn(0f, 1f)
        val n = TextScore.normalize(t.query).split(' ').size
        var bestScore = TextScore.score(line.text, t.query, t.match)
        var bounds = line.bounds
        for (size in setOf(n, n + 1, n - 1)) {
            if (size !in 1..line.words.size) continue
            for (i in 0..line.words.size - size) {
                val window = line.words.subList(i, i + size)
                // EXACT means the whole line; a window would quietly turn it into CONTAINS.
                if (t.match == TextMatch.EXACT && size != line.words.size) continue
                val score = TextScore.score(window.joinToString(" ") { it.text }, t.query, t.match)
                if (score > bestScore) {
                    bestScore = score
                    bounds = window.map { it.bounds }.reduce(Bounds::union)
                }
            }
        }
        return if (bestScore > 0f) Detection(bounds, bestScore * trust, DetectionSource.OCR, line.text) else null
    }

    /** Keeps the near-best candidates in reading order and returns the requested one. */
    private fun pick(all: List<Detection>, min: Float, occurrence: Int): LocateResult {
        val best = all.maxOfOrNull { it.confidence } ?: 0f
        val good = all.filter { it.confidence >= min && it.confidence >= best - TIE_MARGIN }
            .sortedWith(compareBy({ it.bounds.top / ROW_BUCKET }, { it.bounds.left }))
        return LocateResult(good.getOrNull(occurrence), best)
    }

    /** A parent often repeats its child's label; the smaller element is the one to tap. */
    private fun dropContainers(all: List<Detection>): List<Detection> = all.filter { outer ->
        all.none { inner ->
            inner !== outer && inner.bounds != outer.bounds && inner.confidence >= outer.confidence - TIE_MARGIN &&
                inner.bounds.left >= outer.bounds.left && inner.bounds.top >= outer.bounds.top &&
                inner.bounds.right <= outer.bounds.right && inner.bounds.bottom <= outer.bounds.bottom
        }
    }.distinctBy { it.bounds }

    private fun idMatches(actual: String, wanted: String) =
        actual == wanted || (!wanted.contains('/') && actual.substringAfter('/') == wanted)

    private fun inRegion(b: Bounds, region: Bounds?) = region == null || region.contains(b.centerX, b.centerY)

    private fun Bounds.toScreen(f: ScreenFrame, s: ScreenSnapshot) =
        scaled(s.width.toFloat() / f.width, s.height.toFloat() / f.height)

    private companion object {
        const val TIE_MARGIN = 0.05f
        const val ROW_BUCKET = 24
    }
}
