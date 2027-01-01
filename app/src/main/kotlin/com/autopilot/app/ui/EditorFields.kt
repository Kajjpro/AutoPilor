package com.autopilot.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.autopilot.app.autoPilot
import com.autopilot.core.model.Condition
import com.autopilot.core.model.Selector
import com.autopilot.core.model.TextMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private enum class Kind(val label: String) { TEXT("Text"), IMAGE("Image"), VIEW_ID("View id"), POINT("Position") }

private val Selector.kind: Kind get() = when (this) {
    is Selector.Text -> Kind.TEXT
    is Selector.Image -> Kind.IMAGE
    is Selector.ViewId -> Kind.VIEW_ID
    is Selector.Point -> Kind.POINT
}

@Composable
fun SelectorFields(value: Selector, onChange: (Selector) -> Unit, onPick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FilledTonalButton(onClick = onPick, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.CenterFocusStrong, null)
            Text("Pick on screen", Modifier.padding(start = 8.dp))
        }
        ChoiceChips(Kind.entries.map { it to it.label }, value.kind, { k ->
            if (k != value.kind) onChange(
                when (k) {
                    Kind.TEXT -> Selector.Text("")
                    Kind.IMAGE -> Selector.Image("")
                    Kind.VIEW_ID -> Selector.ViewId("")
                    Kind.POINT -> Selector.Point(0.5f, 0.5f)
                },
            )
        })
        when (value) {
            is Selector.Text -> {
                DraftField(value.query, { onChange(value.copy(query = it)) }, "Text or label")
                ChoiceChips(
                    listOf(TextMatch.CONTAINS to "Contains", TextMatch.EXACT to "Exact", TextMatch.FUZZY to "Close enough"),
                    value.match, { onChange(value.copy(match = it)) },
                )
                SwitchRow("Also read text from the picture", "Finds text drawn in games and images. Latin letters only.", value.useOcr) { onChange(value.copy(useOcr = it)) }
                Occurrence(value.occurrence) { onChange(value.copy(occurrence = it)) }
            }
            is Selector.Image -> {
                TemplatePreview(value)
                if (value.templateId.isNotBlank()) {
                    SwitchRow("Same symbol on any box", "Looks only at the symbol. The shape and color of the box behind it can differ.", value.anyBackground) { onChange(value.copy(anyBackground = it)) }
                    Occurrence(value.occurrence) { onChange(value.copy(occurrence = it)) }
                }
            }
            is Selector.ViewId -> {
                DraftField(value.id, { onChange(value.copy(id = it.trim())) }, "View id", supporting = "For example com.example:id/submit, or just submit")
                Occurrence(value.occurrence) { onChange(value.copy(occurrence = it)) }
            }
            is Selector.Point -> {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    NumberField((value.x * 100).roundToLong(), { onChange(value.copy(x = it / 100f)) }, "Across, %", 0L..100L, Modifier.weight(1f))
                    NumberField((value.y * 100).roundToLong(), { onChange(value.copy(y = it / 100f)) }, "Down, %", 0L..100L, Modifier.weight(1f))
                }
                Hint("A fixed position is tapped without checking what is there. Prefer text or an image, and add a check afterwards.", color = Cockpit.Amber)
            }
        }
        if (value !is Selector.Point) Confidence(value, onChange)
    }
}

@Composable
private fun Occurrence(value: Int, onChange: (Int) -> Unit) =
    NumberField(value + 1L, { onChange(it.toInt() - 1) }, "If several match, use number", 1L..50L, Modifier.fillMaxWidth(), "Counted from the top of the screen")

@Composable
private fun Confidence(value: Selector, onChange: (Selector) -> Unit) {
    fun with(v: Float?) = when (value) {
        is Selector.Text -> value.copy(minConfidence = v)
        is Selector.Image -> value.copy(minConfidence = v)
        is Selector.ViewId -> value.copy(minConfidence = v)
        is Selector.Point -> value
    }
    val own = value.minConfidence
    SwitchRow("Own confidence threshold", if (own == null) "Uses the workflow's setting." else null, own != null) { onChange(with(if (it) 0.85f else null)) }
    if (own != null) SliderRow("Minimum match", own, 0.5f..0.99f, 48, { "${(it * 100).roundToInt()}%" }) { onChange(with(it)) }
}

@Composable
private fun TemplatePreview(value: Selector.Image) {
    val templates = LocalContext.current.autoPilot.templates
    val picture by produceState<ImageBitmap?>(null, value.templateId) {
        this.value = withContext(Dispatchers.IO) { templates.bitmap(value.templateId)?.asImageBitmap() }
    }
    val p = picture
    if (p == null) Hint("Use “Pick on screen” and drag a box around the icon or button.")
    else Image(
        p, "Saved image ${value.templateName}", contentScale = ContentScale.Fit,
        modifier = Modifier.heightIn(min = 48.dp, max = 120.dp).widthIn(max = 260.dp).clip(MaterialTheme.shapes.small).background(Cockpit.PanelHigh),
    )
}

private enum class Check(val label: String) { NONE("Nothing"), VISIBLE("Element appears"), GONE("Element disappears"), APP("App is open"), CHANGED("Screen changes") }

private val Condition?.check: Check get() = when (this) {
    null -> Check.NONE
    is Condition.ElementVisible -> Check.VISIBLE
    is Condition.ElementGone -> Check.GONE
    is Condition.ForegroundApp -> Check.APP
    is Condition.ScreenChanged -> Check.CHANGED
}

/** Edits a condition. [allowNone] adds a "Nothing" choice, reported as null. */
@Composable
fun ConditionFields(value: Condition?, onChange: (Condition?) -> Unit, onPick: () -> Unit, allowNone: Boolean, allowChanged: Boolean = true) {
    var choosingApp by remember { mutableStateOf(false) }
    val options = Check.entries.filter { (allowNone || it != Check.NONE) && (allowChanged || it != Check.CHANGED) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChoiceChips(options.map { it to it.label }, value.check, { c ->
            if (c != value.check) {
                val selector = (value as? Condition.ElementVisible)?.target ?: (value as? Condition.ElementGone)?.target ?: Selector.Text("")
                onChange(
                    when (c) {
                        Check.NONE -> null
                        Check.VISIBLE -> Condition.ElementVisible(selector)
                        Check.GONE -> Condition.ElementGone(selector)
                        Check.APP -> Condition.ForegroundApp("")
                        Check.CHANGED -> Condition.ScreenChanged()
                    },
                )
            }
        })
        when (value) {
            null -> Unit
            is Condition.ElementVisible -> SelectorFields(value.target, { onChange(value.copy(target = it)) }, onPick)
            is Condition.ElementGone -> SelectorFields(value.target, { onChange(value.copy(target = it)) }, onPick)
            is Condition.ForegroundApp -> OutlinedButton(onClick = { choosingApp = true }, modifier = Modifier.fillMaxWidth()) {
                Text(value.packageName.ifBlank { "Choose app" })
            }
            is Condition.ScreenChanged -> Hint("Passes when anything visible changes. Checking for a specific element is more reliable.")
        }
    }
    if (choosingApp) AppPickerDialog("Which app?", onDismiss = { choosingApp = false }) { app ->
        choosingApp = false
        if (app != null) onChange(Condition.ForegroundApp(app.packageName))
    }
}

@Composable
fun FieldGroup(title: String, hint: String? = null, content: @Composable () -> Unit) = Panel {
    Row(verticalAlignment = Alignment.CenterVertically) { SectionTitle(title, Modifier.weight(1f)) }
    if (hint != null) Hint(hint, Modifier.padding(top = 2.dp))
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
}
