package com.autopilot.app.ui

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autopilot.app.autoPilot
import com.autopilot.app.data.RunRecord
import com.autopilot.core.engine.LogEvent
import com.autopilot.core.engine.RunState
import com.autopilot.core.engine.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun LogsScreen(onOpen: (String) -> Unit) {
    val app = LocalContext.current.autoPilot
    val runs by app.logs.runs.collectAsStateWithLifecycle()
    val status by app.runner.status.collectAsStateWithLifecycle()
    var clearing by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Logs", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                if (runs.isNotEmpty()) TextButton(onClick = { clearing = true }, enabled = !status.state.isActive) { Text("Clear") }
            }
        }
        if (runs.isEmpty()) item { Hint("Every run is recorded here with each action, check and recovery. The last 100 are kept.") }
        items(runs, key = { it.id }) { r ->
            Panel(onClick = { onOpen(r.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.padding(end = 12.dp).size(10.dp).background(r.state.color(), CircleShape))
                    Column(Modifier.weight(1f)) {
                        Text(r.workflowName, style = MaterialTheme.typography.titleMedium)
                        Hint("${r.state.label()}, ${actions(r.completedActions)}" + (r.endedAt?.let { ", ${duration(it - r.startedAt)}" } ?: ""))
                    }
                    Text(DateUtils.getRelativeTimeSpanString(r.startedAt).toString(), style = MaterialTheme.typography.labelMedium, color = Cockpit.InkDim)
                }
                if (r.detail.isNotBlank() && r.state != RunState.COMPLETED) Hint(r.detail, Modifier.padding(top = 6.dp))
            }
        }
    }
    if (clearing) ConfirmDialog("Clear all logs?", "This removes the history of every run.", "Clear", { clearing = false }) { app.logs.clear() }
}

@Composable
fun LogDetailScreen(id: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.autoPilot
    val runs by app.logs.runs.collectAsStateWithLifecycle()
    val live by app.logs.live.collectAsStateWithLifecycle()
    val run = runs.firstOrNull { it.id == id }
    // Re-read from disk when this run is the one in progress, so the list grows as it happens.
    val events by produceState(emptyList<LogEvent>(), id, live.size) { value = withContext(Dispatchers.IO) { app.logs.events(id) } }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(run?.workflowName ?: "Run", style = MaterialTheme.typography.titleLarge)
                    if (run != null) Text(run.state.label(), color = run.state.color(), style = MaterialTheme.typography.bodyMedium)
                }
                IconButton(
                    enabled = run != null && events.isNotEmpty(),
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, asText(run!!, events))
                        context.startActivity(Intent.createChooser(send, "Share log"))
                    },
                ) { Icon(Icons.Rounded.Share, "Share log") }
            }
        }
        if (events.isEmpty()) item { Hint("This run has no log entries.") }
        items(events) { LogLine(it) }
    }
}

private fun asText(run: RunRecord, events: List<LogEvent>): String = buildString {
    appendLine("${run.workflowName}: ${run.state.label()}. ${run.detail}")
    appendLine("${actions(run.completedActions)}, ${run.retries} retries, ${run.recoveries} recoveries")
    // Share targets reject very large text, so send the end of the log, where the outcome is.
    events.takeLast(1500).forEach { appendLine("${clock(it.timeMs)}  ${it.level}  ${it.message}") }
}
