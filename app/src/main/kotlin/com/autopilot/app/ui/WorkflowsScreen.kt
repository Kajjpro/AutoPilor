package com.autopilot.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autopilot.app.autoPilot
import com.autopilot.core.engine.isActive
import com.autopilot.core.model.Workflow
import com.autopilot.core.model.WorkflowJson
import com.autopilot.core.model.newId
import com.autopilot.core.model.walk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun summary(w: Workflow): String {
    val n = w.steps.walk().count()
    val repeat = when (w.repeatCount) { 0 -> "repeats until stopped"; 1 -> "runs once"; else -> "runs ${w.repeatCount} times" }
    return "$n ${if (n == 1) "step" else "steps"}, $repeat" + if (w.targetLabel.isNotBlank()) ", in ${w.targetLabel}" else ""
}

@Composable
fun WorkflowsScreen(onEdit: (String) -> Unit, onStart: (Workflow) -> Unit, say: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.autoPilot
    val scope = rememberCoroutineScope()
    val workflows by app.workflows.workflows.collectAsStateWithLifecycle()
    val status by app.runner.status.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<Workflow?>(null) }
    var exporting by remember { mutableStateOf<Workflow?>(null) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val w = exporting
        exporting = null
        if (uri != null && w != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)!!.use { it.write(WorkflowJson.encode(w).toByteArray()) } }.isSuccess
            }
            say(if (ok) "Exported “${w.name}”" else "Could not write the file")
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)!!.use { s ->
                        val bytes = s.readNBytesCompat(MAX_IMPORT + 1)
                        require(bytes.size <= MAX_IMPORT)
                        app.workflows.import(bytes.decodeToString())
                    }
                }
            }
            result.onSuccess { say("Imported “${it.name}”. Check its steps before running it.") }
                .onFailure { say("That file is not an AutoPilot workflow") }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Workflows", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                    TextButton(onClick = { importer.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }) { Text("Import") }
                }
            }
            if (workflows.isEmpty()) item { Hint("A workflow is a list of steps, such as “tap Start, wait for the next screen, tap Collect”. Create your first one.") }
            items(workflows, key = { it.id }) { w ->
                var menu by remember { mutableStateOf(false) }
                Panel(Modifier.animateItem(), onClick = { onEdit(w.id) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(w.name.ifBlank { "Untitled" }, style = MaterialTheme.typography.titleMedium)
                            Hint(w.description.ifBlank { summary(w) })
                        }
                        FilledTonalIconButton(
                            onClick = { app.settings.update { it.copy(selectedWorkflowId = w.id) }; onStart(w) }, enabled = !status.state.isActive,
                        ) { Icon(Icons.Rounded.PlayArrow, "Run ${w.name}") }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More for ${w.name}") }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem({ Text("Duplicate") }, onClick = { menu = false; app.workflows.save(w.copy(id = newId(), name = "${w.name} copy")) })
                                DropdownMenuItem({ Text("Export") }, onClick = { menu = false; exporting = w; exporter.launch("${w.name.ifBlank { "workflow" }}.json") })
                                DropdownMenuItem({ Text("Delete") }, onClick = { menu = false; deleting = w })
                            }
                        }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { Workflow(name = "New workflow").let { app.workflows.save(it); onEdit(it.id) } },
            // The button hides its own label from screen readers and relies on the icon's description.
            icon = { Icon(Icons.Rounded.Add, "New workflow") }, text = { Text("New workflow") },
            containerColor = Cockpit.Amber, contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
    deleting?.let { w ->
        ConfirmDialog("Delete “${w.name}”?", "This cannot be undone.", "Delete", onDismiss = { deleting = null }) { app.workflows.delete(w.id) }
    }
}

private const val MAX_IMPORT = 1_000_000

/** InputStream.readNBytes needs API 33. */
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
