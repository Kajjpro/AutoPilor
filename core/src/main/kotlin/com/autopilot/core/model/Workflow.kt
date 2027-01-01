package com.autopilot.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()

@Serializable
enum class SystemAction { BACK, HOME, RECENTS, NOTIFICATIONS }

@Serializable
sealed interface Action {
    @Serializable @SerialName("tap")
    data class Tap(val target: Selector) : Action

    @Serializable @SerialName("long_press")
    data class LongPress(val target: Selector, val durationMs: Long = 800) : Action

    @Serializable @SerialName("swipe")
    data class Swipe(val from: RelPoint, val to: RelPoint, val durationMs: Long = 350) : Action

    /** Types into [target], or into the focused field when no target is given. */
    @Serializable @SerialName("type_text")
    data class TypeText(val text: String, val target: Selector? = null) : Action

    @Serializable @SerialName("wait_for")
    data class WaitFor(val condition: Condition) : Action

    /** Waits until the screen differs from before the previous action and has stopped moving. */
    @Serializable @SerialName("wait_transition")
    data class WaitForTransition(val minChange: Float = 0.10f, val settleMs: Long = 400) : Action

    @Serializable @SerialName("delay")
    data class Delay(val durationMs: Long) : Action

    @Serializable @SerialName("launch_app")
    data class LaunchApp(val packageName: String, val appLabel: String = "") : Action

    @Serializable @SerialName("system")
    data class System(val action: SystemAction) : Action

    @Serializable @SerialName("if")
    data class If(
        val condition: Condition,
        val then: List<Step> = emptyList(),
        val otherwise: List<Step> = emptyList(),
    ) : Action

    /** Runs [steps] up to [times]; stops early as soon as [until] holds. */
    @Serializable @SerialName("loop")
    data class Loop(
        val times: Int = 3,
        val until: Condition? = null,
        val steps: List<Step> = emptyList(),
    ) : Action

    @Serializable @SerialName("stop")
    data class Stop(val success: Boolean = true, val message: String = "") : Action
}

@Serializable
enum class FailureMode { STOP, SKIP, RESTART }

@Serializable
data class StepPolicy(
    val delayBeforeMs: Long = 0,
    val delayAfterMs: Long = 200,
    /** How long to look for the element, or wait for the condition. */
    val timeoutMs: Long = 10_000,
    val verifyTimeoutMs: Long = 5_000,
    /** Extra attempts after the first one fails. */
    val retries: Int = 2,
    val retryBackoffMs: Long = 500,
    val onFailure: FailureMode = FailureMode.STOP,
)

@Serializable
data class Step(
    val id: String = newId(),
    val name: String = "",
    val action: Action,
    val verify: Condition? = null,
    val policy: StepPolicy = StepPolicy(),
    val enabled: Boolean = true,
)

@Serializable
sealed interface Response {
    @Serializable @SerialName("tap")
    data class TapElement(val target: Selector) : Response

    @Serializable @SerialName("back")
    data object PressBack : Response

    /** Hand control back to the person. */
    @Serializable @SerialName("stop")
    data class StopSafely(val message: String = "") : Response
}

/** What to do when something unexpected shows up, checked before every observation. */
@Serializable
data class InterruptionRule(
    val id: String = newId(),
    val name: String,
    val trigger: Condition,
    val response: Response,
    val maxTimes: Int = 5,
    val enabled: Boolean = true,
)

@Serializable
data class Workflow(
    val id: String = newId(),
    val name: String,
    val description: String = "",
    /** When set, the engine opens this app first and returns to it if it loses focus. */
    val targetPackage: String? = null,
    val targetLabel: String = "",
    val steps: List<Step> = emptyList(),
    /** 0 repeats until stopped. */
    val repeatCount: Int = 1,
    val delayBetweenRunsMs: Long = 1_000,
    /** Extra wait before every step, on top of each step's own. */
    val stepDelayMs: Long = 0,
    val minConfidence: Float = 0.85f,
    val stopOnLowConfidence: Boolean = true,
    val interruptions: List<InterruptionRule> = emptyList(),
    val maxRecoveries: Int = 5,
    val maxRuntimeMinutes: Int = 60,
    val updatedAt: Long = 0,
)

fun Action.describe(): String = when (this) {
    is Action.Tap -> "Tap ${target.describe()}"
    is Action.LongPress -> "Long-press ${target.describe()}"
    is Action.Swipe -> "Swipe ${direction()}"
    is Action.TypeText -> "Type text" + (target?.let { " into ${it.describe()}" } ?: "")
    is Action.WaitFor -> "Wait until ${condition.describe()}"
    is Action.WaitForTransition -> "Wait for screen transition"
    is Action.Delay -> "Wait ${formatMs(durationMs)}"
    is Action.LaunchApp -> "Open ${appLabel.ifBlank { packageName }}"
    is Action.System -> when (action) {
        SystemAction.BACK -> "Press Back"
        SystemAction.HOME -> "Press Home"
        SystemAction.RECENTS -> "Open recent apps"
        SystemAction.NOTIFICATIONS -> "Open notifications"
    }
    is Action.If -> "If ${condition.describe()}"
    is Action.Loop -> "Repeat up to $times×" + (until?.let { " until ${it.describe()}" } ?: "")
    is Action.Stop -> if (success) "Finish workflow" else "Stop with error"
}

fun Action.Swipe.direction(): String {
    val dx = to.x - from.x
    val dy = to.y - from.y
    return if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) (if (dx > 0) "right" else "left") else (if (dy > 0) "down" else "up")
}

fun Step.title(): String = name.ifBlank { action.describe() }

fun formatMs(ms: Long): String =
    if (ms < 1000) "$ms ms" else "${(ms / 100) / 10.0}".removeSuffix(".0") + " s"

/** Every step in the tree, depth first. */
fun List<Step>.walk(): Sequence<Step> = sequence {
    for (s in this@walk) {
        yield(s)
        when (val a = s.action) {
            is Action.If -> { yieldAll(a.then.walk()); yieldAll(a.otherwise.walk()) }
            is Action.Loop -> yieldAll(a.steps.walk())
            else -> Unit
        }
    }
}

fun Action.targetOrNull(): Selector? = when (this) {
    is Action.Tap -> target
    is Action.LongPress -> target
    is Action.TypeText -> target
    is Action.WaitFor -> condition.targetOrNull()
    is Action.If -> condition.targetOrNull()
    is Action.Loop -> until?.targetOrNull()
    else -> null
}

/** All targets a workflow refers to, including verification and interruption rules. */
fun Workflow.allTargets(): Sequence<Selector> = sequence {
    for (s in steps.walk()) {
        s.action.targetOrNull()?.let { yield(it) }
        s.verify?.targetOrNull()?.let { yield(it) }
    }
    for (r in interruptions) {
        r.trigger.targetOrNull()?.let { yield(it) }
        (r.response as? Response.TapElement)?.let { yield(it.target) }
    }
}

/** True when the workflow cannot work without screen capture. */
fun Workflow.requiresCapture(): Boolean = allTargets().any { it is Selector.Image }
