package com.autopilot.app.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.autopilot.app.autoPilot
import com.autopilot.app.data.TemplateStore
import com.autopilot.app.vision.BitmapFrame
import com.autopilot.app.vision.OpenCv
import com.autopilot.app.vision.SavedImageMatcher
import com.autopilot.core.detect.Detection
import com.autopilot.core.detect.ElementLocator
import com.autopilot.core.detect.ScreenSnapshot
import com.autopilot.core.detect.SymbolMatcher
import com.autopilot.core.detect.UiNode
import com.autopilot.core.model.Bounds
import com.autopilot.core.model.RelPoint
import com.autopilot.core.model.Selector
import com.autopilot.core.model.TextMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private enum class Mode(val label: String) { ELEMENT("Element"), IMAGE("Image"), POINT("Position") }

/** One way to recognize what was framed, with everything it finds on this same screen. */
private class Look(val selector: Selector.Image, val matches: List<Detection>)

/** How far the screenshot is zoomed in and shifted, in the pixels it is drawn with. */
private data class Zoom(val scale: Float = 1f, val shift: Offset = Offset.Zero) {
    fun toPicture(p: Offset) = (p - shift) / scale

    /** Zooms by [factor], keeping the spot between the fingers under them. */
    fun by(factor: Float, fingers: Offset, moved: Offset, size: IntSize): Zoom {
        val next = (scale * factor).coerceIn(1f, 8f)
        val to = fingers - toPicture(fingers - moved) * next
        return Zoom(next, Offset(to.x.coerceIn(size.width * (1 - next), 0f), to.y.coerceIn(size.height * (1 - next), 0f)))
    }
}

/** Shows a captured screen and turns what the user points at into a selector. */
@Composable
fun PickerScreen(
    shot: ScreenSnapshot, minConfidence: Float, swipe: Boolean, onCancel: () -> Unit,
    onSelect: (Selector) -> Unit, onSwipe: (RelPoint, RelPoint) -> Unit,
) {
    val templates = LocalContext.current.autoPilot.templates
    val scope = rememberCoroutineScope()
    val frame = shot.frame as? BitmapFrame
    var mode by remember { mutableStateOf(if (shot.nodes.any { it.label != null }) Mode.ELEMENT else if (frame != null) Mode.IMAGE else Mode.POINT) }
    var zoom by remember { mutableStateOf(Zoom()) }
    var node by remember { mutableStateOf<UiNode?>(null) }
    var dragFrom by remember { mutableStateOf<Offset?>(null) }
    var dragTo by remember { mutableStateOf<Offset?>(null) }
    var point by remember { mutableStateOf<Offset?>(null) }
    var framed by remember { mutableStateOf<Bounds?>(null) }
    var looks by remember { mutableStateOf<List<Look>?>(null) }
    var look by remember { mutableStateOf<Look?>(null) }
    var number by remember { mutableStateOf(0) }
    fun reset() { node = null; dragFrom = null; dragTo = null; point = null; framed = null; looks = null; look = null; number = 0 }
    val drags = swipe || mode == Mode.IMAGE

    LaunchedEffect(framed) {
        val b = framed
        if (b == null || frame == null) return@LaunchedEffect
        val found = try {
            tryOut(shot, frame, b, minConfidence, templates)
        } catch (e: IOException) {
            emptyList() // The phone is out of storage, so nothing could be saved.
        }
        looks = found
        // The whole picture is the stricter of the two, so the symbol alone has to find more to be worth it.
        look = found.maxByOrNull { it.matches.size }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Cancel") }
            if (swipe) Text("Draw the swipe", style = MaterialTheme.typography.titleLarge)
            else ChoiceChips(Mode.entries.filter { it != Mode.IMAGE || frame != null }.map { it to it.label }, mode, { mode = it; reset() })
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), Alignment.Center) {
            val ratio = shot.width / shot.height.toFloat()
            val w = min(maxWidth, maxHeight * ratio)
            Box(
                Modifier.size(w, w / ratio).clipToBounds().background(Cockpit.PanelHigh)
                    .pointerInput(shot, mode, swipe) {
                        // Positions are kept in the phone's own pixels, independent of how large the picture is drawn here.
                        fun onScreen(p: Offset) = zoom.toPicture(p).let {
                            val k = shot.width / size.width.toFloat()
                            Offset((it.x * k).coerceIn(0f, shot.width.toFloat()), (it.y * k).coerceIn(0f, shot.height.toFloat()))
                        }
                        awaitEachGesture {
                            val start = awaitFirstDown().position
                            var at = start
                            var moving = false
                            var zooming = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val fingers = event.changes.filter { it.pressed }
                                if (fingers.isEmpty()) break
                                if (fingers.size > 1) {
                                    // A second finger means zooming, so what the first one began was not meant as a box.
                                    if (!zooming && moving && drags) reset()
                                    zooming = true
                                    val center = event.calculateCentroid()
                                    if (center != Offset.Unspecified) zoom = zoom.by(event.calculateZoom(), center, event.calculatePan(), size)
                                } else if (!zooming) {
                                    val before = at
                                    at = fingers[0].position
                                    if (!moving && (at - start).getDistance() > viewConfiguration.touchSlop) {
                                        moving = true
                                        if (drags) { reset(); dragFrom = onScreen(start) }
                                    }
                                    if (moving) if (drags) dragTo = onScreen(at) else zoom = zoom.by(1f, at, at - before, size)
                                }
                                event.changes.forEach { it.consume() }
                            }
                            val p = onScreen(at)
                            val a = dragFrom
                            val b = dragTo
                            when {
                                zooming -> Unit
                                moving -> if (drags && !swipe && a != null && b != null) framed = box(a, b)
                                mode == Mode.IMAGE || swipe -> look?.matches?.indexOfFirst { it.bounds.contains(p.x.toInt(), p.y.toInt()) }?.let { if (it >= 0) number = it }
                                else -> { reset(); if (mode == Mode.POINT) point = p else node = nodeAt(shot, p) }
                            }
                        }
                    },
            ) {
                val layer = Modifier.fillMaxSize().graphicsLayer(
                    scaleX = zoom.scale, scaleY = zoom.scale, translationX = zoom.shift.x, translationY = zoom.shift.y, transformOrigin = TransformOrigin(0f, 0f),
                )
                if (frame != null) Image(remember(frame) { frame.bitmap.asImageBitmap() }, "Captured screen", layer, contentScale = ContentScale.FillBounds)
                val digits = remember { Paint().apply { isAntiAlias = true; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD } }
                Canvas(layer) {
                    val k = size.width / shot.width
                    fun line(width: Dp) = width.toPx() / zoom.scale
                    fun outline(b: Bounds, strong: Boolean) = drawRect(
                        if (strong) Cockpit.Amber else Cockpit.Sky.copy(alpha = 0.55f), Offset(b.left * k, b.top * k), Size(b.width * k, b.height * k),
                        style = Stroke(line(if (strong) 3.dp else 1.dp)),
                    )
                    if (mode == Mode.ELEMENT && !swipe) shot.nodes.filter { it.label != null || it.clickable }.forEach { outline(it.bounds, false) }
                    node?.let { outline(it.bounds, true) }
                    val a = dragFrom
                    val b = dragTo
                    if (a != null && b != null) {
                        if (swipe) {
                            drawLine(Cockpit.Amber, a * k, b * k, line(4.dp))
                            drawCircle(Cockpit.Amber, line(9.dp), b * k)
                        } else if (look == null) outline(box(a, b), true)
                    }
                    look?.matches?.forEachIndexed { i, m ->
                        val on = i == number
                        val r = line(10.dp)
                        val corner = Offset(m.bounds.left * k, m.bounds.top * k)
                        outline(m.bounds, on)
                        drawCircle(if (on) Cockpit.Amber else Cockpit.Sky, r, corner)
                        digits.textSize = r * 1.25f
                        drawIntoCanvas { it.nativeCanvas.drawText("${i + 1}", corner.x, corner.y + r * 0.45f, digits) }
                    }
                    point?.let { p ->
                        drawCircle(Cockpit.Amber, line(14.dp), p * k, style = Stroke(line(3.dp)))
                        drawCircle(Cockpit.Amber, line(3.dp), p * k)
                    }
                }
            }
        }
        Surface(color = Cockpit.Panel, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val n = node
                val a = dragFrom
                val b = dragTo
                val p = point
                when {
                    swipe -> if (a != null && b != null) Button(
                        onClick = { onSwipe(a.relative(shot), b.relative(shot)) }, modifier = Modifier.fillMaxWidth(),
                    ) { Text("Use this swipe") } else Hint("Drag from where the swipe starts to where it ends.")

                    n != null -> ElementChoices(n) { s -> scope.launch { onSelect(aimed(shot, s, n)) } }
                    mode == Mode.IMAGE -> Found(framed != null, looks, look, number, { look = it; number = 0 }, onSelect)
                    p != null -> Button(onClick = { p.relative(shot).let { onSelect(Selector.Point(it.x, it.y)) } }, modifier = Modifier.fillMaxWidth()) { Text("Use this position") }
                    mode == Mode.POINT -> Hint("Touch the spot to use. It is tapped without checking what is there.")
                    else -> Hint(if (shot.nodes.isEmpty()) "This app does not describe its screen. Use Image instead." else "Touch an outlined element.")
                }
            }
        }
    }
}

/** Says what the framed picture finds on this screen, before anything is run. */
@Composable
private fun Found(framed: Boolean, looks: List<Look>?, look: Look?, number: Int, onLook: (Look) -> Unit, onSelect: (Selector) -> Unit) {
    when {
        !framed -> Hint("Drag a box around the symbol, icon or button. Use two fingers to zoom in.")
        looks == null -> Hint("Looking for it on this screen…")
        look == null -> Hint("That area is too small or too plain to recognize. Include the whole symbol, or some text or an edge.", color = Cockpit.Amber)
        else -> {
            if (looks.size > 1) ChoiceChips(
                looks.map { it to (if (it.selector.anyBackground) "Same symbol, any box" else "Exact picture") + ": ${it.matches.size}" }, look, onLook,
            )
            val count = look.matches.size
            Hint(
                if (count == 1) "Found it once on this screen."
                else "Found $count on this screen. Number ${number + 1} is tapped first. Touch another number to use that one.",
            )
            Button(onClick = { onSelect(look.selector.copy(occurrence = number)) }, modifier = Modifier.fillMaxWidth()) { Text("Use this") }
        }
    }
}

/** Saves the framed area both ways and searches this screen exactly as a run would, so the preview cannot promise too much. */
private suspend fun tryOut(shot: ScreenSnapshot, frame: BitmapFrame, area: Bounds, min: Float, templates: TemplateStore): List<Look> = withContext(Dispatchers.Default) {
    val side = minOf(frame.width, frame.height)
    val box = area.scaled(frame.width / shot.width.toFloat(), frame.height / shot.height.toFloat())
    val whole = crop(frame, box)?.takeIf(OpenCv::hasDetail)?.let { Selector.Image(templates.add("Image", it, side).id, "Image") }
    val symbol = SymbolMatcher.cutOut(frame.scene, box)?.template?.let { t ->
        val picture = Bitmap.createBitmap(t.crop.pixels, t.crop.width, t.crop.height, Bitmap.Config.ARGB_8888)
        Selector.Image(templates.add("Symbol", picture, side, t.marks).id, "Symbol", anyBackground = true)
    }
    val locator = ElementLocator(SavedImageMatcher(templates)) { emptyList() }
    listOfNotNull(whole, symbol).map { Look(it, locator.locate(shot, it, min).choices) }.filter { it.matches.isNotEmpty() }
}

@Composable
private fun ElementChoices(n: UiNode, onUse: (Selector) -> Unit) {
    val label = n.label
    if (label != null) Button(onClick = { onUse(Selector.Text(label, TextMatch.EXACT)) }, modifier = Modifier.fillMaxWidth()) {
        Text("Use text “$label”", maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    n.viewId?.let { id ->
        OutlinedButton(onClick = { onUse(Selector.ViewId(id)) }, modifier = Modifier.fillMaxWidth()) {
            Text("Use view id ${id.substringAfter('/')}", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (label == null && n.viewId == null) Hint("This element has no text or id. Use Image to recognize it by how it looks.")
}

/** The smallest element under the finger that can be described, or failing that, the smallest one that can be tapped. */
private fun nodeAt(s: ScreenSnapshot, p: Offset): UiNode? {
    val under = s.nodes.filter { it.bounds.contains(p.x.toInt(), p.y.toInt()) }.sortedBy { it.bounds.width.toLong() * it.bounds.height }
    return under.firstOrNull { it.label != null } ?: under.firstOrNull { it.viewId != null } ?: under.firstOrNull { it.clickable }
}

/** When several elements match, finds which occurrence was touched by asking the same locator the engine uses. */
private suspend fun aimed(s: ScreenSnapshot, selector: Selector, n: UiNode): Selector {
    val locator = ElementLocator({ _, _ -> emptyList() }, { emptyList() })
    for (i in 0 until 50) {
        val candidate = when (selector) {
            is Selector.Text -> selector.copy(occurrence = i)
            is Selector.ViewId -> selector.copy(occurrence = i)
            else -> return selector
        }
        val hit = locator.locate(s, candidate, 0.85f).found ?: break
        if (hit.bounds == n.bounds || n.bounds.contains(hit.bounds.centerX, hit.bounds.centerY)) return candidate
    }
    return selector
}

private fun box(a: Offset, b: Offset) =
    Bounds(minOf(a.x, b.x).toInt(), minOf(a.y, b.y).toInt(), maxOf(a.x, b.x).toInt(), maxOf(a.y, b.y).toInt())

private fun Offset.relative(s: ScreenSnapshot) = RelPoint((x / s.width).coerceIn(0f, 1f), (y / s.height).coerceIn(0f, 1f))

private fun crop(f: BitmapFrame, r: Bounds): Bitmap? {
    val left = r.left.coerceIn(0, f.width)
    val top = r.top.coerceIn(0, f.height)
    val w = r.right.coerceIn(left, f.width) - left
    val h = r.bottom.coerceIn(top, f.height) - top
    return if (w < 12 || h < 12) null else Bitmap.createBitmap(f.bitmap, left, top, w, h)
}
