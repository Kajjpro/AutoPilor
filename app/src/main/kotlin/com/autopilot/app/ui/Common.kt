package com.autopilot.app.ui

import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autopilot.app.platform.PRACTICE_PACKAGE
import com.autopilot.core.engine.LogEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = Cockpit.Panel,
        border = BorderStroke(1.dp, Cockpit.Line),
    ) {
        Column(
            (if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(16.dp),
            content = content,
        )
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.titleMedium)

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Cockpit.InkDim, textAlign: TextAlign? = null) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = color, textAlign = textAlign)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChips(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

@Composable
fun SwitchRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Hint(detail)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** A slider that reports its value only when the finger lifts, so dragging does not write to storage on every pixel. */
@Composable
fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, format: (Float) -> String, onChange: (Float) -> Unit) {
    var live by remember(value) { mutableStateOf(value) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(format(live), style = LogText.copy(fontSize = MaterialTheme.typography.bodyLarge.fontSize), color = Cockpit.Amber)
        }
        Slider(value = live, onValueChange = { live = it }, onValueChangeFinished = { onChange(live) }, valueRange = range, steps = steps)
    }
}

/** Text field that keeps its own draft, so typing never fights with the saved value. */
@Composable
fun DraftField(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    supporting: String? = null, singleLine: Boolean = true, keyboard: KeyboardType = KeyboardType.Text,
) {
    var draft by remember { mutableStateOf(value) }
    var sent by remember { mutableStateOf(value) }
    // Accept changes made elsewhere, such as a picked element, but not echoes of our own edits.
    LaunchedEffect(value) { if (value != sent) { draft = value; sent = value } }
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it; sent = it; onChange(it) },
        label = { Text(label) },
        supportingText = supporting?.let { { Text(it) } },
        singleLine = singleLine,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = modifier.fillMaxWidth(),
    )
}

/** Number field that ignores anything that is not a number in range instead of saving nonsense. */
@Composable
fun NumberField(value: Long, onChange: (Long) -> Unit, label: String, range: LongRange, modifier: Modifier = Modifier, supporting: String? = null) {
    var draft by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) { if (draft.toLongOrNull() != value) draft = value.toString() }
    val ok = draft.toLongOrNull()?.let { it in range } == true
    OutlinedTextField(
        value = draft,
        onValueChange = { s ->
            draft = s.filter(Char::isDigit).take(9)
            draft.toLongOrNull()?.takeIf { it in range }?.let(onChange)
        },
        label = { Text(label) },
        isError = !ok,
        supportingText = (if (ok) supporting else "Use ${range.first} to ${range.last}")?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

data class AppEntry(val packageName: String, val label: String)

private fun installedApps(context: Context): List<AppEntry> {
    val pm = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return listOf(AppEntry(PRACTICE_PACKAGE, "Practice screen")) + pm.queryIntentActivities(launcher, 0)
        .map { AppEntry(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        .filter { it.packageName != context.packageName }
        .distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
}

@Composable
fun AppPickerDialog(title: String, allowNone: String? = null, onDismiss: () -> Unit, onPick: (AppEntry?) -> Unit) {
    val context = LocalContext.current
    val apps by produceState<List<AppEntry>?>(null) { value = withContext(Dispatchers.IO) { installedApps(context) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            val list = apps
            if (list == null) Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() }
            else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                val colors = @Composable { ListItemDefaults.colors(containerColor = Color.Transparent) }
                if (allowNone != null) item {
                    ListItem(headlineContent = { Text(allowNone) }, colors = colors(), modifier = Modifier.clickable { onPick(null) })
                }
                items(list, key = { it.packageName }) { app ->
                    ListItem(
                        headlineContent = { Text(app.label) },
                        supportingContent = { Text(app.packageName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = colors(),
                        modifier = Modifier.clickable { onPick(app) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(confirm, color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)

@Composable
fun LogLine(e: LogEvent, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(clock(e.timeMs), style = LogText, color = Cockpit.InkDim, modifier = Modifier.width(66.dp))
        Text(e.message, style = LogText, color = e.level.color())
    }
}

fun actions(n: Int) = if (n == 1) "1 action" else "$n actions"

fun clock(ms: Long): String = DateFormat.format("HH:mm:ss", Date(ms)).toString()

fun duration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
