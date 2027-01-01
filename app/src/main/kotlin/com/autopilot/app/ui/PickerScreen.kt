package com.autopilot.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.autopilot.app.autoPilot
import com.autopilot.app.vision.BitmapFrame
import com.autopilot.app.vision.OpenCv
import com.autopilot.core.detect.ElementLocator
import com.autopilot.core.detect.ScreenSnapshot
import com.autopilot.core.detect.UiNode
import com.autopilot.core.model.Bounds
import com.autopilot.core.model.RelPoint
import com.autopilot.core.model.Selector
import com.autopilot.core.model.TextMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Mode(val label: String) { ELEMENT("Element"), IMAGE("Image"), POINT("Position") }

/** Shows a captured screen and turns what the user points at into a selector. */
@Composable
fun PickerScreen(
    shot: ScreenSnapshot, swipe: Boolean, onCancel: () -> Unit,
    onSelect: (Selector) -> Unit, onSwipe: (RelPoint, RelPoint) -> Unit,
) {
    val templates = LocalContext.current.autoPilot.templates
    val scope = rememberCoroutineScope()
    val frame = shot.frame as? BitmapFrame
    var mode by remember { mutableStateOf(if (shot.nodes.any { it.label != null }) Mode.ELEMENT else if (frame != null) Mode.IMAGE else Mode.POINT) }
    var node by remember { mutableStateOf<UiNode?>(null) }
    var dragFrom by remember { mutableStateOf<Offset?>(null) }
    var dragTo by remember { mutableStateOf<Offset?>(null) }
    var point by remember { mutableStateOf<Offset?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    fun reset() { node = null; dragFrom = null; dragTo = null; point = null; error = null }
    val drags = swipe || mode == Mode.IMAGE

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
                Modifier.size(w, w / ratio).background(Cockpit.PanelHigh)
                    .pointerInput(mode, swipe) {
                        // Positions are kept in the phone's own pixels, independent of how large the picture is drawn here.
                        val k = shot.width / size.width.toFloat()
                        if (drags) detectDragGestures(
                            onDragStart = { reset(); dragFrom = it * k; dragTo = it * k },
                            onDrag = { change, _ ->
                                change.consume()
                                dragTo = Offset((change.position.x * k).coerceIn(0f, shot.width.toFloat()), (change.position.y * k).coerceIn(0f, shot.height.toFloat()))
                            },
                        ) else detectTapGestures { at ->
                            val p = at * k
                            reset()
                            if (mode == Mode.POINT) point = p else node = nodeAt(shot, p)
                        }
                    },
            ) {
                if (frame != null) Image(remember(frame) { frame.bitmap.asImageBitmap() }, "Captured screen", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                Canvas(Modifier.fillMaxSize()) {
                    val k = size.width / shot.width
                    fun outline(b: Bounds, strong: Boolean) = drawRect(
                        if (strong) Cockpit.Amber else Cockpit.Sky.copy(alpha = 0.55f), Offset(b.left * k, b.top * k), Size(b.width * k, b.height * k),
                        style = Stroke(if (strong) 3.dp.toPx() else 1.dp.toPx()),
                    )
                    if (mode == Mode.ELEMENT && !swipe) shot.nodes.filter { it.label != null || it.clickable }.forEach { outline(it.bounds, false) }
                    node?.let { outline(it.bounds, true) }
                    val a = dragFrom
                    val b = dragTo
                    if (a != null && b != null) {
                        if (swipe) {
                            drawLine(Cockpit.Amber, a * k, b * k, 4.dp.toPx())
                            drawCircle(Cockpit.Amber, 9.dp.toPx(), b * k)
                        } else outline(box(a, b), true)
                    }
                    point?.let { p ->
                        drawCircle(Cockpit.Amber, 14.dp.toPx(), p * k, style = Stroke(3.dp.toPx()))
                        drawCircle(Cockpit.Amber, 3.dp.toPx(), p * k)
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

                    mode == Mode.IMAGE -> {
                        error?.let { Hint(it, color = Cockpit.Amber) }
                        if (a == null || b == null) Hint("Drag a box around the icon or button. Keep it tight, and leave out anything that changes, such as numbers.")
                        else Button(modifier = Modifier.fillMaxWidth(), onClick = {
                            scope.launch {
                                val info = withContext(Dispatchers.Default) {
                                    crop(frame!!, shot, box(a, b))?.takeIf(OpenCv::hasDetail)
                                        ?.let { templates.add("Image", it, minOf(frame.width, frame.height)) }
                                }
                                if (info == null) error = "That area is too small or too plain to recognize. Include an edge, icon or some text."
                                else onSelect(Selector.Image(info.id, info.name))
                            }
                        }) { Text("Use this image") }
                    }

                    p != null -> Button(onClick = { p.relative(shot).let { onSelect(Selector.Point(it.x, it.y)) } }, modifier = Modifier.fillMaxWidth()) { Text("Use this position") }
                    mode == Mode.POINT -> Hint("Touch the spot to use. It is tapped without checking what is there.")
                    else -> Hint(if (shot.nodes.isEmpty()) "This app does not describe its screen. Use Image instead." else "Touch an outlined element.")
                }
            }
        }
    }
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
    val locator = ElementLocator({ _, _, _ -> emptyList() }, { emptyList() })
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

private fun crop(f: BitmapFrame, s: ScreenSnapshot, b: Bounds): Bitmap? {
    val r = b.scaled(f.width / s.width.toFloat(), f.height / s.height.toFloat())
    val left = r.left.coerceIn(0, f.width)
    val top = r.top.coerceIn(0, f.height)
    val w = r.right.coerceIn(left, f.width) - left
    val h = r.bottom.coerceIn(top, f.height) - top
    return if (w < 12 || h < 12) null else Bitmap.createBitmap(f.bitmap, left, top, w, h)
}
