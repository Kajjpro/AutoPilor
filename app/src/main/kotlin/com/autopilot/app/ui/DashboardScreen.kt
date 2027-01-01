package com.autopilot.app.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autopilot.app.autoPilot
import com.autopilot.app.platform.AutoPilotAccessibilityService
import com.autopilot.app.platform.CaptureService
import com.autopilot.app.vision.BitmapFrame
import com.autopilot.core.engine.RunState
import com.autopilot.core.engine.RunStatus
import com.autopilot.core.engine.isActive
import com.autopilot.core.model.Workflow
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun DashboardScreen(onStart: (Workflow) -> Unit, onOpenWorkflows: () -> Unit, onOpenLogs: () -> Unit) {
    val app = LocalContext.current.autoPilot
    val status by app.runner.status.collectAsStateWithLifecycle()
    val workflows by app.workflows.workflows.collectAsStateWithLifecycle()
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val frame by app.runner.lastFrame.collectAsStateWithLifecycle()
    val events by app.logs.live.collectAsStateWithLifecycle()
    val active = status.state.isActive
    val selected = workflows.firstOrNull { it.id == (if (active) status.workflowId else settings.selectedWorkflowId) } ?: workflows.firstOrNull()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HorizonDial(status.state, passProgress(status), Modifier.padding(top = 8.dp).size(188.dp))
        StatusText(status)

        WorkflowSelector(selected, workflows, enabled = !active, onOpenWorkflows) { w -> app.settings.update { it.copy(selectedWorkflowId = w.id) } }

        AnimatedContent(active, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "controls") { running ->
            if (running) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val paused = status.state == RunState.PAUSED
                FilledTonalButton(onClick = { if (paused) app.runner.resume() else app.runner.pause() }, modifier = Modifier.weight(1f).height(56.dp)) {
                    Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null)
                    Text(if (paused) "Resume" else "Pause", Modifier.padding(start = 8.dp))
                }
                Button(
                    onClick = { app.runner.stop() }, modifier = Modifier.weight(1.4f).height(56.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) {
                    Icon(Icons.Rounded.Stop, null)
                    Text("Stop now", Modifier.padding(start = 8.dp))
                }
            } else Button(
                onClick = { selected?.let(onStart) }, enabled = selected != null, modifier = Modifier.fillMaxWidth().height(56.dp),
            ) {
                Icon(Icons.Rounded.PlayArrow, null)
                Text("Start", Modifier.padding(start = 8.dp))
            }
        }

        SetupPanel()
        Counters(status)
        PreviewPanel(frame, status)
        Panel {
            SliderRow("Speed", settings.speed, 0.5f..3f, steps = 9, format = { "%.2f×".format(it) }) { v -> app.settings.update { it.copy(speed = v) } }
            Hint("Changes delays between actions. AutoPilot still waits for every check to pass.")
        }
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Latest activity", Modifier.weight(1f))
                TextButton(onClick = onOpenLogs) { Text("All logs") }
            }
            if (events.isEmpty()) Hint("Each action and check appears here while a workflow runs.")
            else events.takeLast(8).asReversed().forEach { LogLine(it) }
        }
    }
}

private fun passProgress(s: RunStatus): Float? = when {
    s.state == RunState.COMPLETED -> 1f
    s.state.isActive && s.totalIterations > 1 -> (s.iteration - 1).coerceAtLeast(0) / s.totalIterations.toFloat()
    else -> null
}

@Composable
private fun StatusText(s: RunStatus) {
    val color by animateColorAsState(s.state.color(), label = "status")
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.heightIn(min = 72.dp)) {
        AnimatedContent(
            s.state, label = "state",
            transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut()) },
        ) { Text(it.label(), style = MaterialTheme.typography.headlineSmall, color = if (it == RunState.IDLE) Cockpit.Ink else color) }
        val line = when {
            s.state.isActive -> s.detail.ifBlank { s.stepTitle }
            s.state == RunState.IDLE -> "Choose a workflow and press Start"
            else -> s.detail
        }
        Text(
            line, style = MaterialTheme.typography.bodyMedium, color = Cockpit.InkDim, textAlign = TextAlign.Center,
            maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun WorkflowSelector(selected: Workflow?, all: List<Workflow>, enabled: Boolean, onOpenWorkflows: () -> Unit, onSelect: (Workflow) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Panel(onClick = when { !enabled -> null; all.isEmpty() -> onOpenWorkflows; else -> ({ open = true }) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(selected?.name ?: "No workflows yet", style = MaterialTheme.typography.titleMedium)
                    Hint(selected?.let(::summary) ?: "Create one to get started")
                }
                if (enabled) Icon(Icons.Rounded.UnfoldMore, "Choose workflow", tint = Cockpit.InkDim)
            }
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            all.forEach { w -> DropdownMenuItem(text = { Text(w.name) }, onClick = { open = false; onSelect(w) }) }
        }
    }
}

/** Lists only what is still missing, and disappears when everything is set up. */
@Composable
private fun SetupPanel() {
    val context = LocalContext.current
    val service by AutoPilotAccessibilityService.instance.collectAsStateWithLifecycle()
    val capturing by context.autoPilot.capture.active.collectAsStateWithLifecycle()
    var explain by remember { mutableStateOf(false) }
    var notify by remember { mutableStateOf(canNotify(context)) }
    LifecycleResumeEffect(Unit) { notify = canNotify(context); onPauseOrDispose { } }
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        notify = ok
        // After two refusals Android stops asking, so settings is the only way left.
        if (!ok) openAppInfo(context)
    }
    val askCapture = rememberCaptureRequest { }
    if (explain) AccessibilityDialog { explain = false }

    AnimatedVisibility(service == null || !capturing || !notify, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Panel {
            SectionTitle("Finish setup")
            if (service == null) SetupRow("Accessibility access", "Required. Lets AutoPilot tap, swipe and read buttons.", "Allow") { explain = true }
            if (!capturing) SetupRow("Screen capture", "For image matching, OCR and the preview. Android asks each time.", "Turn on", askCapture)
            if (!notify && Build.VERSION.SDK_INT >= 33)
                SetupRow("Notifications", "Shows a Stop button and tells you about errors.", "Allow") { askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
}

@Composable
private fun SetupRow(title: String, detail: String, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Hint(detail)
        }
        FilledTonalButton(onClick = onClick) { Text(action) }
    }
}

@Composable
private fun Counters(s: RunStatus) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.state.isActive) { while (s.state.isActive) { now = System.currentTimeMillis(); delay(1_000) } }
    val elapsed = if (s.startedAt == 0L) 0L else (s.endedAt ?: now) - s.startedAt
    Panel {
        Row(Modifier.fillMaxWidth()) {
            Counter("Actions", "${s.completedActions}")
            Counter("Retries", "${s.retries}")
            Counter("Recoveries", "${s.recoveries}")
            Counter("Time", duration(elapsed))
        }
        if (s.iteration > 0 && s.totalIterations != 1) {
            Hint("Pass ${s.iteration}" + if (s.totalIterations > 0) " of ${s.totalIterations}" else ", repeating until stopped", Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun RowScope.Counter(label: String, value: String) = Column(Modifier.weight(1f)) {
    Text(value, style = Readout, maxLines = 1)
    Text(label, style = MaterialTheme.typography.labelMedium, color = Cockpit.InkDim, maxLines = 1)
}

@Composable
private fun PreviewPanel(frame: BitmapFrame?, s: RunStatus) {
    val context = LocalContext.current
    val capturing by context.autoPilot.capture.active.collectAsStateWithLifecycle()
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("Live preview", Modifier.weight(1f))
            if (capturing) TextButton(onClick = { CaptureService.stop(context) }, enabled = !s.state.isActive) { Text("Turn capture off") }
        }
        if (frame == null) {
            Hint(if (capturing) "The automated app's screen appears here once a workflow runs." else "Turn on screen capture to see what AutoPilot sees.")
        } else {
            Hint("The automated app as AutoPilot last saw it. Runs wait while this screen is open.", Modifier.padding(bottom = 10.dp))
            Box(Modifier.fillMaxWidth(), Alignment.Center) {
                Box(
                    Modifier.fillMaxWidth(if (frame.width < frame.height) 0.6f else 1f).aspectRatio(frame.width / frame.height.toFloat())
                        .clip(MaterialTheme.shapes.small).background(Cockpit.PanelHigh),
                ) {
                    Image(frame.bitmap.asImageBitmap(), "Screen as last seen", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    val d = s.lastDetection
                    if (d != null && s.screenWidth > 0) Canvas(Modifier.fillMaxSize()) {
                        val sx = size.width / s.screenWidth
                        val sy = size.height / s.screenHeight
                        drawRoundRect(
                            Cockpit.Amber, Offset(d.bounds.left * sx, d.bounds.top * sy), Size(d.bounds.width * sx, d.bounds.height * sy),
                            CornerRadius(4.dp.toPx()), Stroke(2.dp.toPx()),
                        )
                    }
                }
            }
            s.lastDetection?.let {
                Hint("${it.label.ifBlank { it.source.label }.take(40)}: ${(it.confidence * 100).roundToInt()}% by ${it.source.label}", Modifier.padding(top = 8.dp))
            }
        }
    }
}
