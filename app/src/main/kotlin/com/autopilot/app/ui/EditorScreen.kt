package com.autopilot.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autopilot.app.autoPilot
import com.autopilot.app.platform.AutoPilotAccessibilityService
import com.autopilot.core.engine.isActive
import com.autopilot.core.model.Action
import com.autopilot.core.model.Condition
import com.autopilot.core.model.EditorRow
import com.autopilot.core.model.InterruptionRule
import com.autopilot.core.model.RelPoint
import com.autopilot.core.model.Response
import com.autopilot.core.model.Selector
import com.autopilot.core.model.Slot
import com.autopilot.core.model.Workflow
import com.autopilot.core.model.WorkflowTree
import com.autopilot.core.model.WorkflowValidator
import com.autopilot.core.model.describe
import com.autopilot.core.model.title
import kotlin.math.roundToInt

/** Puts a picked element where it was asked for. [purpose] is "kind:id". */
private fun Workflow.withPicked(purpose: String, picked: Selector): Workflow {
    val (kind, id) = purpose.split(':', limit = 2)
    fun Condition?.aim(): Condition = if (this is Condition.ElementGone) Condition.ElementGone(picked) else Condition.ElementVisible(picked)
    return when (kind) {
        "ACTION" -> copy(steps = WorkflowTree.update(steps, id) { s ->
            s.copy(
                action = when (val a = s.action) {
                    is Action.Tap -> a.copy(target = picked)
                    is Action.LongPress -> a.copy(target = picked)
                    is Action.TypeText -> a.copy(target = picked)
                    is Action.WaitFor -> a.copy(condition = a.condition.aim())
                    is Action.If -> a.copy(condition = a.condition.aim())
                    is Action.Loop -> a.copy(until = a.until.aim())
                    else -> a
                },
            )
        })
        "VERIFY" -> copy(steps = WorkflowTree.update(steps, id) { it.copy(verify = it.verify.aim()) })
        "TRIGGER" -> copy(interruptions = interruptions.map { if (it.id == id) it.copy(trigger = it.trigger.aim()) else it })
        "DISMISS" -> copy(interruptions = interruptions.map { if (it.id == id) it.copy(response = Response.TapElement(picked)) else it })
        else -> this
    }
}

private fun Workflow.withSwipe(id: String, from: RelPoint, to: RelPoint) =
    copy(steps = WorkflowTree.update(steps, id) { s -> (s.action as? Action.Swipe)?.let { s.copy(action = it.copy(from = from, to = to)) } ?: s })

@Composable
fun EditorScreen(workflowId: String, onBack: () -> Unit, onStart: (Workflow) -> Unit, say: (String) -> Unit) {
    val app = LocalContext.current.autoPilot
    val activity = LocalActivity.current
    val workflows by app.workflows.workflows.collectAsStateWithLifecycle()
    val captured by app.picker.captured.collectAsStateWithLifecycle()
    val w = workflows.firstOrNull { it.id == workflowId }
    // Saved, because Android may recreate this screen while the user is in another app picking an element.
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var ruleId by rememberSaveable { mutableStateOf<String?>(null) }
    var purpose by rememberSaveable { mutableStateOf<String?>(null) }
    var explainAccess by remember { mutableStateOf(false) }

    if (w == null) { LaunchedEffect(Unit) { onBack() }; return }
    // Every change is saved at once; there is no unsaved state to lose.
    fun edit(f: (Workflow) -> Workflow) = app.workflows.edit(w.id, f)
    fun beginPicking() {
        if (!app.picker.begin(w.targetPackage)) explainAccess = true
        else if (w.targetPackage == null) activity?.moveTaskToBack(true)
    }
    // Without a picture of the screen there is little to pick from, so ask for it now. Saying no still allows picking by text.
    val askCapture = rememberCaptureRequest { beginPicking() }
    fun pick(p: String) {
        if (app.runner.status.value.state.isActive) return say("Stop the running workflow first")
        purpose = p
        if (AutoPilotAccessibilityService.instance.value == null || app.capture.active.value) beginPicking() else askCapture()
    }
    if (explainAccess) AccessibilityDialog { explainAccess = false }

    val shot = captured
    val why = purpose
    if (shot != null && why != null) {
        fun done() { purpose = null; app.picker.clear() }
        BackHandler { done() }
        PickerScreen(
            shot, w.minConfidence, swipe = why.startsWith("SWIPE"), onCancel = ::done,
            onSelect = { s -> edit { it.withPicked(why, s) }; done() },
            onSwipe = { a, b -> edit { it.withSwipe(why.substringAfter(':'), a, b) }; done() },
        )
        return
    }

    val step = editing?.let { WorkflowTree.find(w.steps, it) }
    val rule = ruleId?.let { id -> w.interruptions.firstOrNull { it.id == id } }
    BackHandler(step != null || rule != null) { if (step != null) editing = null else ruleId = null }
    AnimatedContent(
        if (step != null) "step" else if (rule != null) "rule" else "list",
        transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "editor",
    ) { page ->
        when {
            page == "step" && step != null -> StepEditor(
                step, { s -> edit { it.copy(steps = WorkflowTree.update(it.steps, s.id) { s }) } },
                { pick("$it:${step.id}") }, { editing = null },
            )
            page == "rule" && rule != null -> RuleEditor(
                rule, { r -> edit { x -> x.copy(interruptions = x.interruptions.map { if (it.id == r.id) r else it }) } },
                { pick("$it:${rule.id}") }, { ruleId = null },
                { ruleId = null; edit { x -> x.copy(interruptions = x.interruptions.filterNot { it.id == rule.id }) } },
            )
            page == "list" -> StepList(w, ::edit, { editing = it }, { ruleId = it }, onBack, onStart, say)
        }
    }
}

@Composable
private fun StepList(
    w: Workflow, edit: ((Workflow) -> Workflow) -> Unit, openStep: (String) -> Unit, openRule: (String) -> Unit,
    onBack: () -> Unit, onStart: (Workflow) -> Unit, say: (String) -> Unit,
) {
    val app = LocalContext.current.autoPilot
    val status by app.runner.status.collectAsStateWithLifecycle()
    var addTo by remember { mutableStateOf<Slot?>(null) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val rows = remember(w.steps) { WorkflowTree.rows(w.steps) }
    val issues = remember(w) { WorkflowValidator.validate(w, app.templates::exists) }
    val badSteps = issues.mapNotNull { it.stepId }.toSet()
    // Marks where a paused run is.
    val current = status.stepId.takeIf { status.state.isActive && status.workflowId == w.id }

    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "top") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text(w.name.ifBlank { "Untitled" }, Modifier.weight(1f).padding(horizontal = 4.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1)
                FilledTonalButton(
                    onClick = {
                        app.settings.update { it.copy(selectedWorkflowId = w.id) }
                        if (issues.isEmpty()) onStart(w) else say(issues.first().message)
                    },
                    enabled = !status.state.isActive,
                ) { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp)); Text("Run", Modifier.padding(start = 6.dp)) }
            }
        }
        item(key = "settings") { RunSettings(w, edit, settingsOpen) { settingsOpen = !settingsOpen } }
        if (issues.isNotEmpty() && w.steps.isNotEmpty()) item(key = "issues") {
            Panel { issues.take(4).forEach { Hint(it.message, color = Cockpit.Amber) } }
        }
        item(key = "steps") { SectionTitle("Steps", Modifier.padding(top = 10.dp, start = 4.dp)) }
        items(
            rows,
            key = {
                when (it) {
                    is EditorRow.StepRow -> it.step.id
                    is EditorRow.BranchRow -> "b${it.slot}"
                    is EditorRow.AddRow -> "a${it.slot}"
                }
            },
        ) { row ->
            Box(Modifier.animateItem().padding(start = (row.depth * 18).dp)) {
                when (row) {
                    is EditorRow.StepRow -> StepCard(row, row.step.id in badSteps, row.step.id == current, { openStep(row.step.id) }) { f -> edit { it.copy(steps = f(it.steps)) } }
                    is EditorRow.BranchRow -> Text(row.label, Modifier.padding(start = 4.dp, top = 2.dp), style = MaterialTheme.typography.labelLarge, color = Cockpit.Sky)
                    is EditorRow.AddRow -> TextButton(onClick = { addTo = row.slot }) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                        Text(if (row.depth == 0) "Add step" else "Add step here", Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
        item(key = "interruptions") { Interruptions(w, edit, openRule) }
    }
    addTo?.let { slot ->
        AddStepSheet(onDismiss = { addTo = null }) { s ->
            addTo = null
            edit { it.copy(steps = WorkflowTree.append(it.steps, slot, s)) }
            openStep(s.id)
        }
    }
}

@Composable
private fun StepCard(row: EditorRow.StepRow, problem: Boolean, running: Boolean, onOpen: () -> Unit, change: ((List<com.autopilot.core.model.Step>) -> List<com.autopilot.core.model.Step>) -> Unit) {
    val s = row.step
    var menu by remember { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.medium, color = Cockpit.Panel,
        border = BorderStroke(if (running) 2.dp else 1.dp, if (running) Cockpit.Sky else if (problem) Cockpit.Amber else Cockpit.Line),
        modifier = Modifier.fillMaxWidth().alpha(if (s.enabled) 1f else 0.5f),
    ) {
        Row(Modifier.clickable(role = Role.Button, onClick = onOpen).padding(start = 14.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(row.number, Modifier.width(34.dp), style = LogText, color = Cockpit.InkDim)
            Icon(s.action.icon(), null, Modifier.size(22.dp), tint = Cockpit.Amber)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(s.title(), style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                val check = s.verify
                if (problem) Hint("Needs attention", color = Cockpit.Amber)
                else if (check != null) Hint("Check: ${check.describe()}")
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More for step ${row.number}") }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    @Composable fun entry(label: String, enabled: Boolean = true, f: (List<com.autopilot.core.model.Step>) -> List<com.autopilot.core.model.Step>) =
                        DropdownMenuItem({ Text(label) }, onClick = { menu = false; change(f) }, enabled = enabled)
                    entry("Move up", !row.isFirst) { WorkflowTree.move(it, s.id, -1) }
                    entry("Move down", !row.isLast) { WorkflowTree.move(it, s.id, 1) }
                    entry("Duplicate") { WorkflowTree.duplicate(it, s.id) }
                    entry(if (s.enabled) "Turn off" else "Turn on") { l -> WorkflowTree.update(l, s.id) { it.copy(enabled = !it.enabled) } }
                    entry("Delete") { WorkflowTree.remove(it, s.id) }
                }
            }
        }
    }
}

@Composable
private fun RunSettings(w: Workflow, edit: ((Workflow) -> Workflow) -> Unit, open: Boolean, onToggle: () -> Unit) {
    var choosingApp by remember { mutableStateOf(false) }
    Panel {
        DraftField(w.name, { v -> edit { it.copy(name = v) } }, "Name")
        OutlinedButton(onClick = { choosingApp = true }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Text(if (w.targetPackage == null) "Choose the app to automate" else "App: ${w.targetLabel.ifBlank { w.targetPackage.orEmpty() }}")
        }
        if (w.targetPackage == null) Hint("With an app chosen, AutoPilot opens it first and returns to it if something else takes over.", Modifier.padding(top = 4.dp))
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onToggle).padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                SectionTitle("Run settings")
                Hint("${summary(w)}, ${(w.minConfidence * 100).roundToInt()}% confidence")
            }
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Collapse" else "Expand")
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DraftField(w.description, { v -> edit { it.copy(description = v) } }, "Description (optional)", singleLine = false)
                NumberField(w.stepDelayMs, { v -> edit { it.copy(stepDelayMs = v) } }, "Wait before every step, ms", 0L..600_000L, Modifier.fillMaxWidth(), "1000 is one second")
                NumberField(w.repeatCount.toLong(), { v -> edit { it.copy(repeatCount = v.toInt()) } }, "Number of passes", 0L..100_000L, Modifier.fillMaxWidth(), "0 repeats until you stop it")
                NumberField(w.delayBetweenRunsMs, { v -> edit { it.copy(delayBetweenRunsMs = v) } }, "Wait between passes, ms", 0L..3_600_000L, Modifier.fillMaxWidth())
                NumberField(w.maxRuntimeMinutes.toLong(), { v -> edit { it.copy(maxRuntimeMinutes = v.toInt()) } }, "Time limit, minutes", 1L..1_440L, Modifier.fillMaxWidth())
                NumberField(w.maxRecoveries.toLong(), { v -> edit { it.copy(maxRecoveries = v.toInt()) } }, "Times to return to the app", 0L..100L, Modifier.fillMaxWidth())
                SliderRow("Minimum confidence", w.minConfidence, 0.5f..0.99f, 48, { "${(it * 100).roundToInt()}%" }) { v -> edit { it.copy(minConfidence = v) } }
                SwitchRow("Stop when unsure", "Ends the run if the best match falls just short of that.", w.stopOnLowConfidence) { v -> edit { it.copy(stopOnLowConfidence = v) } }
            }
        }
    }
    if (choosingApp) AppPickerDialog("App to automate", allowNone = "No specific app", onDismiss = { choosingApp = false }) { a ->
        choosingApp = false
        edit { it.copy(targetPackage = a?.packageName, targetLabel = a?.label.orEmpty()) }
    }
}

@Composable
private fun Interruptions(w: Workflow, edit: ((Workflow) -> Workflow) -> Unit, openRule: (String) -> Unit) = Panel(Modifier.padding(top = 14.dp)) {
    SectionTitle("Interruptions")
    Hint("Pop-ups and ads that can appear at any moment. AutoPilot looks for these before every action.", Modifier.padding(top = 2.dp, bottom = 6.dp))
    w.interruptions.forEach { r ->
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { openRule(r.id) }.padding(vertical = 10.dp).alpha(if (r.enabled) 1f else 0.5f)) {
            Column {
                Text(r.name.ifBlank { "Untitled" }, style = MaterialTheme.typography.bodyLarge)
                Hint("When ${r.trigger.describe()}: ${r.response.describe()}")
            }
        }
    }
    TextButton(onClick = {
        val r = InterruptionRule(name = "Pop-up", trigger = Condition.ElementVisible(Selector.Text("")), response = Response.PressBack)
        edit { it.copy(interruptions = it.interruptions + r) }
        openRule(r.id)
    }) { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Text("Add interruption", Modifier.padding(start = 6.dp)) }
}

private fun Response.describe() = when (this) {
    is Response.TapElement -> "tap ${target.describe()}"
    Response.PressBack -> "press Back"
    is Response.StopSafely -> "stop the run"
}

@Composable
private fun RuleEditor(r: InterruptionRule, onChange: (InterruptionRule) -> Unit, onPick: (String) -> Unit, onBack: () -> Unit, onDelete: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to workflow") }
                Text("Interruption", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        }
        item {
            FieldGroup("When this happens") {
                DraftField(r.name, { onChange(r.copy(name = it)) }, "Name")
                ConditionFields(r.trigger, { c -> if (c != null) onChange(r.copy(trigger = c)) }, { onPick("TRIGGER") }, allowNone = false, allowChanged = false)
            }
        }
        item {
            FieldGroup("Do this") {
                val kinds = listOf("tap" to "Tap an element", "back" to "Press Back", "stop" to "Stop the run")
                val kind = when (r.response) { is Response.TapElement -> "tap"; Response.PressBack -> "back"; is Response.StopSafely -> "stop" }
                ChoiceChips(kinds, kind, { k ->
                    if (k != kind) onChange(r.copy(response = when (k) { "tap" -> Response.TapElement(Selector.Text("")); "back" -> Response.PressBack; else -> Response.StopSafely() }))
                })
                (r.response as? Response.TapElement)?.let { t -> SelectorFields(t.target, { onChange(r.copy(response = Response.TapElement(it))) }) { onPick("DISMISS") } }
                NumberField(r.maxTimes.toLong(), { onChange(r.copy(maxTimes = it.toInt())) }, "Give up after, times per run", 1L..1_000L, Modifier.fillMaxWidth())
                SwitchRow("Enabled", null, r.enabled) { onChange(r.copy(enabled = it)) }
            }
        }
    }
}
