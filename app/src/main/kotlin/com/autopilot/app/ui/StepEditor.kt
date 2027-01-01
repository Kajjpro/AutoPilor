package com.autopilot.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.autopilot.core.model.Action
import com.autopilot.core.model.Condition
import com.autopilot.core.model.FailureMode
import com.autopilot.core.model.RelPoint
import com.autopilot.core.model.Selector
import com.autopilot.core.model.Step
import com.autopilot.core.model.StepPolicy
import com.autopilot.core.model.SystemAction
import com.autopilot.core.model.describe
import kotlin.math.roundToInt

fun Action.icon(): ImageVector = when (this) {
    is Action.Tap -> Icons.Rounded.TouchApp
    is Action.LongPress -> Icons.Rounded.PanTool
    is Action.Swipe -> Icons.Rounded.Swipe
    is Action.TypeText -> Icons.Rounded.Keyboard
    is Action.WaitFor -> Icons.Rounded.HourglassEmpty
    is Action.WaitForTransition -> Icons.Rounded.Transform
    is Action.Delay -> Icons.Rounded.Timer
    is Action.LaunchApp -> Icons.Rounded.Apps
    is Action.System -> Icons.Rounded.PhoneAndroid
    is Action.If -> Icons.AutoMirrored.Rounded.CallSplit
    is Action.Loop -> Icons.Rounded.Repeat
    is Action.Stop -> Icons.Rounded.Flag
}

private class NewStep(val title: String, val detail: String, val create: () -> Step)

private val swipeUp = Action.Swipe(RelPoint(0.5f, 0.75f), RelPoint(0.5f, 0.25f))

/** Inputs that should change something start with a check, so "verify before continuing" is the default. */
private val newSteps = listOf(
    NewStep("Tap", "Find an element and tap it") { Step(action = Action.Tap(Selector.Text("")), verify = Condition.ScreenChanged()) },
    NewStep("Long-press", "Find an element and hold it") { Step(action = Action.LongPress(Selector.Text("")), verify = Condition.ScreenChanged()) },
    NewStep("Swipe", "Scroll or drag") { Step(action = swipeUp, verify = Condition.ScreenChanged()) },
    NewStep("Type text", "Fill in a field") { Step(action = Action.TypeText(""), verify = Condition.ScreenChanged()) },
    NewStep("Wait for something", "An element, an app, or a change") { Step(action = Action.WaitFor(Condition.ElementVisible(Selector.Text("")))) },
    NewStep("Wait for transition", "Until the next screen has loaded and settled") { Step(action = Action.WaitForTransition()) },
    NewStep("Pause", "Wait a fixed time") { Step(action = Action.Delay(1_000)) },
    NewStep("If", "Do different steps depending on the screen") {
        Step(action = Action.If(Condition.ElementVisible(Selector.Text(""))), policy = StepPolicy(timeoutMs = 1_500))
    },
    NewStep("Repeat", "Run some steps several times") { Step(action = Action.Loop()) },
    NewStep("Open app", "Launch or switch to an app") { Step(action = Action.LaunchApp("")) },
    NewStep("System button", "Back, Home, recents or notifications") { Step(action = Action.System(SystemAction.BACK)) },
    NewStep("Finish", "End the workflow here") { Step(action = Action.Stop()) },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddStepSheet(onDismiss: () -> Unit, onAdd: (Step) -> Unit) = ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Cockpit.Panel) {
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Text("Add a step", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.titleLarge) }
        items(newSteps, key = { it.title }) { n ->
            ListItem(
                headlineContent = { Text(n.title) },
                supportingContent = { Text(n.detail) },
                leadingContent = { Icon(remember(n) { n.create().action.icon() }, null, tint = Cockpit.Amber) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable { onAdd(n.create()) },
            )
        }
    }
}

/** What a picked element should be used for. */
enum class PickFor { ACTION, VERIFY, SWIPE }

@Composable
fun StepEditor(step: Step, onChange: (Step) -> Unit, onPick: (PickFor) -> Unit, onBack: () -> Unit) {
    fun action(a: Action) = onChange(step.copy(action = a))
    fun policy(f: StepPolicy.() -> StepPolicy) = onChange(step.copy(policy = step.policy.f()))
    val a = step.action
    val container = a is Action.If || a is Action.Loop || a is Action.Stop

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to workflow") }
            Text(a.describe(), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleLarge, maxLines = 2)
        }
        ActionFields(a, ::action) { onPick(if (a is Action.Swipe) PickFor.SWIPE else PickFor.ACTION) }

        if (!container) FieldGroup("Check that it worked", "AutoPilot continues only after this passes.") {
            ConditionFields(step.verify, { onChange(step.copy(verify = it)) }, { onPick(PickFor.VERIFY) }, allowNone = true)
            if (step.verify != null) NumberField(step.policy.verifyTimeoutMs, { v -> policy { copy(verifyTimeoutMs = v) } }, "Give it up to, ms", 100L..120_000L, Modifier.fillMaxWidth())
        }

        if (a !is Action.Stop) FieldGroup("Timing") {
            val p = step.policy
            NumberField(p.delayBeforeMs, { v -> policy { copy(delayBeforeMs = v) } }, "Wait before, ms", 0L..600_000L, Modifier.fillMaxWidth())
            if (!container) NumberField(p.delayAfterMs, { v -> policy { copy(delayAfterMs = v) } }, "Wait after, ms", 0L..600_000L, Modifier.fillMaxWidth())
            if (a !is Action.Loop && a !is Action.Delay && a !is Action.System && a !is Action.Swipe && a !is Action.LaunchApp)
                NumberField(p.timeoutMs, { v -> policy { copy(timeoutMs = v) } }, "Keep looking for, ms", 0L..600_000L, Modifier.fillMaxWidth())
        }
        if (!container) FieldGroup("If it fails") {
            val p = step.policy
            NumberField(p.retries.toLong(), { v -> policy { copy(retries = v.toInt()) } }, "Extra tries", 0L..20L, Modifier.fillMaxWidth())
            NumberField(p.retryBackoffMs, { v -> policy { copy(retryBackoffMs = v) } }, "Wait between tries, ms", 0L..60_000L, Modifier.fillMaxWidth(), "Grows with each try")
            Text("Then", style = MaterialTheme.typography.bodyLarge)
            ChoiceChips(
                listOf(FailureMode.STOP to "Stop the run", FailureMode.SKIP to "Skip this step", FailureMode.RESTART to "Start the next pass"),
                p.onFailure, { v -> policy { copy(onFailure = v) } },
            )
        }
        FieldGroup("Step") {
            DraftField(step.name, { onChange(step.copy(name = it)) }, "Name (optional)")
            SwitchRow("Enabled", "Turn off to skip this step without deleting it.", step.enabled) { onChange(step.copy(enabled = it)) }
        }
    }
}

@Composable
private fun ActionFields(a: Action, onChange: (Action) -> Unit, onPick: () -> Unit) {
    var choosingApp by remember { mutableStateOf(false) }
    when (a) {
        is Action.Tap -> FieldGroup("Tap what?") { SelectorFields(a.target, { onChange(a.copy(target = it)) }, onPick) }
        is Action.LongPress -> FieldGroup("Hold what?") {
            SelectorFields(a.target, { onChange(a.copy(target = it)) }, onPick)
            NumberField(a.durationMs, { onChange(a.copy(durationMs = it)) }, "Hold for, ms", 300L..10_000L, Modifier.fillMaxWidth())
        }
        is Action.Swipe -> FieldGroup("Swipe where?") {
            val presets = listOf(
                "Up" to swipeUp, "Down" to Action.Swipe(swipeUp.to, swipeUp.from),
                "Left" to Action.Swipe(RelPoint(0.85f, 0.5f), RelPoint(0.15f, 0.5f)), "Right" to Action.Swipe(RelPoint(0.15f, 0.5f), RelPoint(0.85f, 0.5f)),
            )
            ChoiceChips(
                presets.map { it.second.from to it.first }, presets.firstOrNull { it.second.from == a.from && it.second.to == a.to }?.second?.from,
                { from -> presets.first { it.second.from == from }.second.let { onChange(a.copy(from = it.from, to = it.to)) } },
            )
            OutlinedButton(onClick = onPick, modifier = Modifier.fillMaxWidth()) { Text("Draw it on screen") }
            NumberField(a.durationMs, { onChange(a.copy(durationMs = it)) }, "Takes, ms", 50L..10_000L, Modifier.fillMaxWidth(), "Slower swipes drag; faster ones fling")
        }
        is Action.TypeText -> FieldGroup("Type what?") {
            DraftField(a.text, { onChange(a.copy(text = it)) }, "Text", singleLine = false)
            Hint("Saved as plain text in this workflow. Do not use it for passwords; AutoPilot refuses to type into password fields.")
            SwitchRow("Choose the field", if (a.target == null) "Off: types into the field that already has the cursor." else null, a.target != null) {
                onChange(a.copy(target = if (it) Selector.Text("") else null))
            }
            a.target?.let { t -> SelectorFields(t, { onChange(a.copy(target = it)) }, onPick) }
        }
        is Action.WaitFor -> FieldGroup("Wait for what?") {
            ConditionFields(a.condition, { it?.let { c -> onChange(a.copy(condition = c)) } }, onPick, allowNone = false)
        }
        is Action.WaitForTransition -> FieldGroup("Transition", "Compares the screen with how it looked before the previous action.") {
            SliderRow("How much must change", a.minChange, 0.01f..0.9f, 88, { "${(it * 100).roundToInt()}%" }) { onChange(a.copy(minChange = it)) }
            NumberField(a.settleMs, { onChange(a.copy(settleMs = it)) }, "Then stay still for, ms", 0L..10_000L, Modifier.fillMaxWidth())
        }
        is Action.Delay -> FieldGroup("Pause") { NumberField(a.durationMs, { onChange(Action.Delay(it)) }, "Wait for, ms", 0L..3_600_000L, Modifier.fillMaxWidth()) }
        is Action.LaunchApp -> FieldGroup("Open which app?") {
            OutlinedButton(onClick = { choosingApp = true }, modifier = Modifier.fillMaxWidth()) { Text(a.appLabel.ifBlank { a.packageName }.ifBlank { "Choose app" }) }
        }
        is Action.System -> FieldGroup("Which button?") {
            ChoiceChips(
                listOf(SystemAction.BACK to "Back", SystemAction.HOME to "Home", SystemAction.RECENTS to "Recent apps", SystemAction.NOTIFICATIONS to "Notifications"),
                a.action, { onChange(Action.System(it)) },
            )
        }
        is Action.If -> FieldGroup("If…", "Add the steps for each case in the workflow.") {
            ConditionFields(a.condition, { it?.let { c -> onChange(a.copy(condition = c)) } }, onPick, allowNone = false)
        }
        is Action.Loop -> FieldGroup("Repeat", "Add the steps to repeat in the workflow.") {
            NumberField(a.times.toLong(), { onChange(a.copy(times = it.toInt())) }, "At most, times", 1L..10_000L, Modifier.fillMaxWidth())
            Text("Stop early when", style = MaterialTheme.typography.bodyLarge)
            ConditionFields(a.until, { onChange(a.copy(until = it)) }, onPick, allowNone = true)
        }
        is Action.Stop -> FieldGroup("Finish") {
            SwitchRow("Count as success", "Off marks the run as failed.", a.success) { onChange(a.copy(success = it)) }
            DraftField(a.message, { onChange(a.copy(message = it)) }, "Message for the log (optional)")
        }
    }
    if (choosingApp && a is Action.LaunchApp) AppPickerDialog("Open which app?", onDismiss = { choosingApp = false }) { app ->
        choosingApp = false
        if (app != null) onChange(Action.LaunchApp(app.packageName, app.label))
    }
}
