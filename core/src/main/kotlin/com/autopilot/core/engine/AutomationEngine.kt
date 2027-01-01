package com.autopilot.core.engine

import com.autopilot.core.detect.Detection
import com.autopilot.core.detect.ElementLocator
import com.autopilot.core.detect.ScreenSnapshot
import com.autopilot.core.model.Action
import com.autopilot.core.model.Condition
import com.autopilot.core.model.FailureMode
import com.autopilot.core.model.InterruptionRule
import com.autopilot.core.model.Response
import com.autopilot.core.model.Step
import com.autopilot.core.model.SystemAction
import com.autopilot.core.model.Selector
import com.autopilot.core.model.Workflow
import com.autopilot.core.model.describe
import com.autopilot.core.model.requiresCapture
import com.autopilot.core.model.title
import com.autopilot.core.model.walk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.roundToInt

data class EngineConfig(
    /** AutoPilot's own package: while it is in front, the run waits instead of fighting the user. */
    val selfPackage: String,
    /** System dialogs only the person should answer (permissions, installs). The run stops safely on these. */
    val humanOnlyPackages: Set<String> = emptySet(),
    /** Calls and similar: wait for them to end rather than dismissing them. */
    val waitForPackages: Set<String> = emptySet(),
    val pollMs: Long = 250,
    val minTapIntervalMs: Long = 500,
    /** Scores this far below the threshold count as "maybe", which triggers a safe stop. */
    val uncertaintyMargin: Float = 0.15f,
    val launchTimeoutMs: Long = 15_000,
)

/**
 * Runs a workflow: observe, act, verify, and only then move on.
 *
 * Stopping is coroutine cancellation: cancel the job that called [run] and no further input is sent.
 */
class AutomationEngine(
    private val device: DeviceController,
    private val reader: ScreenReader,
    private val locator: ElementLocator,
    private val clock: EngineClock,
    private val logSink: LogSink,
    private val config: EngineConfig,
    /** Scales delays and polling; timeouts are left alone so a fast run does not give up sooner. */
    private val speed: () -> Float = { 1f },
) {
    private val _status = MutableStateFlow(RunStatus())
    val status: StateFlow<RunStatus> = _status.asStateFlow()
    private val pauseRequested = MutableStateFlow(false)

    fun pause() { pauseRequested.value = true }
    fun resume() { pauseRequested.value = false }

    suspend fun run(workflow: Workflow): RunStatus {
        pauseRequested.value = false
        _status.value = RunStatus(
            state = RunState.RUNNING, workflowId = workflow.id, workflowName = workflow.name,
            totalIterations = workflow.repeatCount, startedAt = clock.now(),
        )
        try {
            Run(workflow).execute()
        } catch (e: CancellationException) {
            log(LogLevel.WARNING, "Stopped by user")
            finish(RunState.STOPPED, "Stopped by user")
            throw e
        } catch (e: Halt) {
            val state = if (e.success) RunState.COMPLETED else if (e.safeStop) RunState.STOPPED else RunState.FAILED
            log(if (e.success) LogLevel.SUCCESS else LogLevel.ERROR, e.reason)
            finish(state, e.reason)
        } catch (e: Exception) {
            val reason = "Unexpected error: ${e.message ?: e::class.simpleName}"
            log(LogLevel.ERROR, reason)
            finish(RunState.FAILED, reason)
        }
        return _status.value
    }

    private fun finish(state: RunState, detail: String) =
        _status.update { it.copy(state = state, detail = detail, endedAt = clock.now()) }

    private fun log(level: LogLevel, message: String, stepId: String? = _status.value.stepId) =
        logSink.log(LogEvent(clock.now(), level, message, stepId))

    /** Ends the whole run. [safeStop] marks a deliberate stop rather than a failed step. */
    private class Halt(val reason: String, val success: Boolean = false, val safeStop: Boolean = false) : Exception(reason)

    /** Abandons the current pass and starts the next one. */
    private class RestartPass : Exception()

    private sealed interface Outcome {
        /** [before] is the screen just before the input, the baseline for verification. */
        data class Done(val before: ScreenSnapshot?) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    private inner class Run(private val w: Workflow) {
        private val startedAt = clock.now()
        private val guard = TapGuard(config.minTapIntervalMs, radiusPx = 24)
        private val ruleUses = HashMap<String, Int>()
        private val allowedPackages: Set<String>? = allowedPackages()
        private var homePackage: String? = w.targetPackage
        private var beforeLastAction: ScreenSnapshot? = null
        private var recoveries = 0
        private var warnedNoFrame = false
        /** Found by looking at the picture, so anything drawn on top hides it. */
        private val Selector.isSeen get() = this is Selector.Image || this is Selector.Text && useOcr
        private val needsPicture = w.requiresCapture()
        private var blindSince: Long? = null

        suspend fun execute() {
            log(LogLevel.INFO, "Started “${w.name}”")
            w.targetPackage?.let { launchAndWait(it, w.targetLabel.ifBlank { it }) }
            var pass = 0
            var failedPasses = 0
            while (w.repeatCount == 0 || pass < w.repeatCount) {
                pass++
                _status.update { it.copy(iteration = pass) }
                if (w.repeatCount != 1) log(LogLevel.INFO, "Pass $pass" + if (w.repeatCount > 0) " of ${w.repeatCount}" else "", null)
                try {
                    runSteps(w.steps)
                    failedPasses = 0
                } catch (e: RestartPass) {
                    // Without this cap a permanently broken step would loop forever.
                    if (++failedPasses >= MAX_FAILED_PASSES) throw Halt("Stopped after $failedPasses failed passes in a row")
                }
                if (w.repeatCount == 0 || pass < w.repeatCount) pace(w.delayBetweenRunsMs)
            }
            if (failedPasses > 0) throw Halt("The last pass did not finish")
            val n = _status.value.completedActions
            throw Halt(if (n == 1) "1 action completed" else "$n actions completed", success = true)
        }

        private suspend fun runSteps(steps: List<Step>) {
            for (s in steps) if (s.enabled) runStep(s)
        }

        private suspend fun runStep(step: Step) {
            enter(step)
            val p = step.policy
            pace(w.stepDelayMs)
            when (val a = step.action) {
                is Action.If -> {
                    pace(p.delayBeforeMs)
                    val holds = awaitCondition(a.condition, beforeLastAction, p.timeoutMs)
                    log(LogLevel.INFO, "If ${a.condition.describe()}: ${if (holds) "yes" else "no"}")
                    runSteps(if (holds) a.then else a.otherwise)
                }
                is Action.Loop -> {
                    pace(p.delayBeforeMs)
                    for (i in 1..a.times) {
                        val until = a.until
                        if (until != null && awaitCondition(until, beforeLastAction, timeoutMs = 0)) {
                            log(LogLevel.INFO, "Loop ended: ${until.describe()}", step.id)
                            break
                        }
                        runSteps(a.steps)
                    }
                }
                is Action.Stop -> throw Halt(
                    a.message.ifBlank { if (a.success) "Workflow finished" else "Stopped by the workflow" }, success = a.success,
                )
                else -> runWithRetries(step)
            }
        }

        private suspend fun runWithRetries(step: Step) {
            val p = step.policy
            pace(p.delayBeforeMs)
            var reason = ""
            var sentFrom: ScreenSnapshot? = null
            for (attempt in 0..p.retries) {
                if (attempt > 0) {
                    _status.update { it.copy(retries = it.retries + 1) }
                    log(LogLevel.WARNING, "$reason. Retry $attempt of ${p.retries}")
                    pace(p.retryBackoffMs * attempt)
                    // The input may have worked and only shown up late. Repeating it would be a duplicate tap.
                    val sent = sentFrom
                    val check = step.verify
                    if (sent != null && check != null && holds(check, observe(), sent)) {
                        log(LogLevel.INFO, "The earlier action took effect late; not repeating it")
                        complete(step)
                        return
                    }
                }
                when (val out = perform(step)) {
                    is Outcome.Failed -> reason = out.reason
                    is Outcome.Done -> {
                        if (out.before != null) {
                            beforeLastAction = out.before
                            if (sentFrom == null) sentFrom = out.before
                        }
                        pace(p.delayAfterMs)
                        val check = step.verify
                        if (check == null || awaitCondition(check, out.before ?: beforeLastAction, p.verifyTimeoutMs)) {
                            if (check != null) log(LogLevel.INFO, "Verified: ${check.describe()}")
                            complete(step)
                            return
                        }
                        reason = "Could not verify that ${check.describe()}"
                    }
                }
            }
            when (p.onFailure) {
                FailureMode.STOP -> throw Halt("“${step.title()}” failed: $reason")
                FailureMode.SKIP -> log(LogLevel.WARNING, "$reason. Skipping this step")
                FailureMode.RESTART -> {
                    log(LogLevel.WARNING, "$reason. Starting the next pass")
                    throw RestartPass()
                }
            }
        }

        private fun enter(step: Step) {
            _status.update { it.copy(state = RunState.RUNNING, stepId = step.id, stepTitle = step.title(), detail = "") }
        }

        private fun complete(step: Step) {
            _status.update { it.copy(completedActions = it.completedActions + 1) }
            log(LogLevel.SUCCESS, "${step.title()} ✓")
        }

        private suspend fun perform(step: Step): Outcome {
            val p = step.policy
            return when (val a = step.action) {
                is Action.Tap -> touch(a.target, p.timeoutMs, "Tap") { x, y -> device.tap(x, y) }
                is Action.LongPress -> touch(a.target, p.timeoutMs, "Long-press") { x, y -> device.longPress(x, y, a.durationMs) }
                is Action.Swipe -> {
                    val s = observe()
                    fun px(f: Float, size: Int) = (f * size).toInt().coerceIn(1, size - 2)
                    val x1 = px(a.from.x, s.width); val y1 = px(a.from.y, s.height)
                    val x2 = px(a.to.x, s.width); val y2 = px(a.to.y, s.height)
                    log(LogLevel.ACTION, "Swipe ($x1, $y1) → ($x2, $y2)")
                    sent(device.swipe(x1, y1, x2, y2, a.durationMs), s)
                }
                is Action.TypeText -> {
                    var s = observe()
                    var at: Detection? = null
                    a.target?.let { t ->
                        val (snap, d) = find(t, p.timeoutMs) ?: return Outcome.Failed(notFound(t))
                        s = snap; at = d
                    }
                    if (s.nodes.any { it.password && it.editable && at?.bounds == it.bounds })
                        throw Halt("Stopped: AutoPilot does not type into password fields", safeStop = true)
                    log(LogLevel.ACTION, "Type ${a.text.length} characters")
                    sent(device.typeText(a.text, at?.bounds), s)
                }
                is Action.WaitFor ->
                    if (awaitCondition(a.condition, beforeLastAction, p.timeoutMs)) Outcome.Done(null)
                    else Outcome.Failed("Timed out waiting until ${a.condition.describe()}")
                is Action.WaitForTransition -> awaitTransition(a, p.timeoutMs)
                is Action.Delay -> { pace(a.durationMs); Outcome.Done(null) }
                is Action.LaunchApp -> {
                    val before = reader.read()
                    launchAndWait(a.packageName, a.appLabel.ifBlank { a.packageName })
                    Outcome.Done(before)
                }
                is Action.System -> {
                    val s = observe()
                    log(LogLevel.ACTION, a.describe())
                    sent(device.system(a.action), s)
                }
                is Action.If, is Action.Loop, is Action.Stop -> error("Handled by runStep")
            }
        }

        private fun sent(ok: Boolean, before: ScreenSnapshot): Outcome =
            if (ok) Outcome.Done(before) else Outcome.Failed("Android did not accept the input")

        private suspend fun touch(target: Selector, timeoutMs: Long, verb: String, send: suspend (Int, Int) -> Boolean): Outcome {
            var located = find(target, timeoutMs, requireEnabled = true) ?: return Outcome.Failed(notFound(target))
            while (true) {
                val b = located.second.bounds
                val wait = guard.remaining(b.centerX, b.centerY, clock.now())
                if (wait > 0) clock.sleep(wait)
                val wasPaused = checkpoint()
                if (wait <= 0 && !wasPaused) break
                // Time has passed, so look again rather than tap a stale position.
                located = find(target, timeoutMs, requireEnabled = true) ?: return Outcome.Failed(notFound(target))
            }
            val (snap, hit) = located
            val x = hit.bounds.centerX
            val y = hit.bounds.centerY
            log(LogLevel.ACTION, "$verb ${target.describe()} at ($x, $y), ${hit.source.label} ${(hit.confidence * 100).roundToInt()}%")
            guard.record(x, y, clock.now())
            val ok = send(x, y)
            return sent(ok, snap)
        }

        private var lastMissBest = 0f

        private fun notFound(t: Selector) =
            "Could not find ${t.describe()}" + if (lastMissBest > 0f) " (closest match ${(lastMissBest * 100).roundToInt()}%)" else ""

        /**
         * Looks for [target] until it shows up in the same place twice in a row, so moving elements are not tapped mid-animation.
         * Halts when the best candidate is close to, but below, the threshold.
         */
        private suspend fun find(target: Selector, timeoutMs: Long, requireEnabled: Boolean = false): Pair<ScreenSnapshot, Detection>? {
            val deadline = clock.now() + timeoutMs
            val min = target.minConfidence ?: w.minConfidence
            var previous: Detection? = null
            var misses = 0
            lastMissBest = 0f
            while (true) {
                val s = observe()
                val r = locator.locate(s, target, min, requireEnabled)
                val d = r.found
                if (d != null) {
                    lastMissBest = 0f
                    // With many similar matches the first choice can change between looks. Stay with the earlier one as long as it is there.
                    val settled = if (target is Selector.Point) d else previous?.let { p -> r.matches.firstOrNull { near(p, it, s) } }
                    if (settled != null) {
                        _status.update { it.copy(lastDetection = settled, screenWidth = s.width, screenHeight = s.height) }
                        return s to settled
                    }
                } else {
                    lastMissBest = r.best
                    if (++misses == 2 && target.isSeen) device.uncover()
                    if (target is Selector.Image && s.frame == null && !warnedNoFrame) {
                        warnedNoFrame = true
                        log(LogLevel.WARNING, "No screen image available; image matching needs screen capture")
                    }
                }
                previous = d
                // A found-but-unsettled element gets one extra look past the deadline.
                if (clock.now() >= deadline && d == null) break
                if (clock.now() >= deadline + SETTLE_GRACE_MS) break
                poll()
            }
            if (w.stopOnLowConfidence && lastMissBest >= min - config.uncertaintyMargin && lastMissBest < min) {
                throw Halt(
                    "Stopped safely: ${target.describe()} matched at only ${(lastMissBest * 100).roundToInt()}% (needs ${(min * 100).roundToInt()}%)",
                    safeStop = true,
                )
            }
            return null
        }

        private fun near(a: Detection, b: Detection, s: ScreenSnapshot): Boolean {
            // A tap lands in the middle, so an element may drift by a good part of its own size and still be hit.
            val tolerance = maxOf(maxOf(s.width, s.height) / 100, minOf(b.bounds.width, b.bounds.height) / 3)
            return abs(a.bounds.centerX - b.bounds.centerX) <= tolerance && abs(a.bounds.centerY - b.bounds.centerY) <= tolerance
        }

        private suspend fun awaitCondition(c: Condition, before: ScreenSnapshot?, timeoutMs: Long): Boolean {
            val deadline = clock.now() + timeoutMs
            val seen = when (c) { is Condition.ElementVisible -> c.target.isSeen; is Condition.ElementGone -> c.target.isSeen; else -> false }
            var moved = false
            while (true) {
                val yes = holds(c, observe(), before)
                if (yes && c !is Condition.ElementGone) return true
                // Nothing in sight, as wanted or not: it may just be behind our own controls.
                if (seen && !moved && (yes || c is Condition.ElementVisible && clock.now() < deadline)) { moved = true; device.uncover() }
                if (yes) {
                    // One missed detection is not proof that something is gone.
                    poll()
                    if (holds(c, observe(), before)) return true
                }
                if (clock.now() >= deadline) return false
                poll()
            }
        }

        private suspend fun holds(c: Condition, s: ScreenSnapshot, before: ScreenSnapshot?): Boolean = when (c) {
            is Condition.ElementVisible -> {
                val r = locator.locate(s, c.target, c.target.minConfidence ?: w.minConfidence)
                r.found?.let { d -> _status.update { it.copy(lastDetection = d, screenWidth = s.width, screenHeight = s.height) } }
                r.found != null
            }
            is Condition.ElementGone -> {
                val min = c.target.minConfidence ?: w.minConfidence
                // Without a frame an image cannot be shown to be gone.
                if (c.target is Selector.Image && s.frame == null) false
                else locator.locate(s, c.target, min).let { it.found == null && it.best < min - config.uncertaintyMargin }
            }
            is Condition.ForegroundApp -> s.packageName == c.packageName
            is Condition.ScreenChanged -> before != null && s.changeFrom(before) >= c.minChange
        }

        private suspend fun awaitTransition(a: Action.WaitForTransition, timeoutMs: Long): Outcome {
            val baseline = beforeLastAction ?: observe()
            val deadline = clock.now() + timeoutMs
            var last: ScreenSnapshot? = null
            var stableSince = clock.now()
            while (true) {
                val s = observe()
                val prev = last
                if (prev == null || s.changeFrom(prev) > STILL_THRESHOLD) stableSince = clock.now()
                last = s
                val change = s.changeFrom(baseline)
                if (change >= a.minChange && clock.now() - stableSince >= a.settleMs) {
                    log(LogLevel.INFO, "Screen changed by ${(change * 100).roundToInt()}% and settled")
                    return Outcome.Done(null)
                }
                if (clock.now() >= deadline) return Outcome.Failed("No screen transition (changed ${(change * 100).roundToInt()}%)")
                poll()
            }
        }

        // ---- Observation, interruptions and recovery ----

        /** Reads the screen, dealing with anything unexpected first. Everything the engine sees goes through here. */
        private suspend fun observe(): ScreenSnapshot {
            var foreignSince: Long? = null
            while (true) {
                checkpoint()
                val s = reader.read()
                val pkg = s.packageName
                if (s.locked) throw Halt("Stopped safely: the screen is locked", safeStop = true)
                if (needsPicture) {
                    val since = if (s.frame != null) null else blindSince ?: clock.now()
                    blindSince = since
                    if (since != null && clock.now() - since > BLIND_MS)
                        throw Halt("Stopped safely: AutoPilot cannot see the screen. Either screen capture was turned off, or this app does not allow it", safeStop = true)
                }
                if (pkg == config.selfPackage) { waitOut("Paused while AutoPilot is open"); continue }
                if (pkg in config.waitForPackages && allowedPackages?.contains(pkg) != true) { waitOut("Waiting for the call to end"); continue }
                if (pkg in config.humanOnlyPackages && allowedPackages?.contains(pkg) != true)
                    throw Halt("Stopped safely: a system dialog needs your decision", safeStop = true)

                val rule = w.interruptions.firstOrNull { it.enabled && holds(it.trigger, s, null) }
                if (rule != null) { respond(rule, s); continue }

                if (pkg != null && allowedPackages != null && pkg !in allowedPackages) {
                    val since = foreignSince ?: clock.now().also { foreignSince = it }
                    // Brief flashes of another window are normal during transitions.
                    val grace = if (pkg == SYSTEM_UI) SHADE_GRACE_MS else FOREIGN_GRACE_MS
                    if (clock.now() - since >= grace) {
                        foreignSince = null
                        returnToApp(pkg)
                    } else clock.sleep(config.pollMs)
                    continue
                }
                if (pkg != null && allowedPackages != null) homePackage = pkg
                if (_status.value.state != RunState.RUNNING) _status.update { it.copy(state = RunState.RUNNING, detail = "") }
                return s
            }
        }

        private suspend fun waitOut(detail: String) {
            if (_status.value.detail != detail) {
                log(LogLevel.INFO, detail)
                _status.update { it.copy(state = RunState.PAUSED, detail = detail) }
            }
            clock.sleep(WAIT_POLL_MS)
        }

        private suspend fun respond(rule: InterruptionRule, s: ScreenSnapshot) {
            val used = (ruleUses[rule.id] ?: 0) + 1
            ruleUses[rule.id] = used
            if (used > rule.maxTimes) throw Halt("“${rule.name}” kept coming back after ${rule.maxTimes} tries")
            _status.update { it.copy(state = RunState.RECOVERING, detail = rule.name, recoveries = it.recoveries + 1) }
            log(LogLevel.WARNING, "Interruption: ${rule.name}")
            when (val r = rule.response) {
                is Response.StopSafely -> throw Halt("Stopped safely: ${r.message.ifBlank { rule.name }}", safeStop = true)
                Response.PressBack -> device.system(SystemAction.BACK)
                is Response.TapElement -> {
                    val d = locator.locate(s, r.target, r.target.minConfidence ?: w.minConfidence, requireEnabled = true).found
                    if (d == null) log(LogLevel.WARNING, "Could not find ${r.target.describe()} to dismiss it")
                    else {
                        val wait = guard.remaining(d.bounds.centerX, d.bounds.centerY, clock.now())
                        if (wait > 0) clock.sleep(wait)
                        checkpoint()
                        guard.record(d.bounds.centerX, d.bounds.centerY, clock.now())
                        device.tap(d.bounds.centerX, d.bounds.centerY)
                    }
                }
            }
            clock.sleep(RECOVERY_SETTLE_MS)
        }

        private suspend fun returnToApp(from: String) {
            recoveries++
            if (recoveries > w.maxRecoveries) throw Halt("Gave up after ${w.maxRecoveries} recoveries: $from keeps opening")
            _status.update { it.copy(state = RunState.RECOVERING, detail = "Returning to the app", recoveries = it.recoveries + 1) }
            val home = homePackage
            // Back is gentler because it keeps the app's state; relaunch if that was not enough last time.
            if (recoveries % 2 == 1 || home == null) {
                log(LogLevel.WARNING, "Unexpected app $from; pressing Back")
                device.system(SystemAction.BACK)
            } else {
                log(LogLevel.WARNING, "Still in $from; reopening $home")
                device.launchApp(home)
            }
            clock.sleep(RECOVERY_SETTLE_MS)
        }

        private suspend fun launchAndWait(pkg: String, label: String) {
            checkpoint()
            log(LogLevel.ACTION, "Open $label")
            if (!device.launchApp(pkg)) throw Halt("$label could not be opened. Is it installed?")
            val deadline = clock.now() + config.launchTimeoutMs
            while (true) {
                checkpoint()
                val s = reader.read()
                if (s.locked) throw Halt("Stopped safely: the screen is locked", safeStop = true)
                if (s.packageName in config.humanOnlyPackages && s.packageName != pkg)
                    throw Halt("Stopped safely: a system dialog needs your decision", safeStop = true)
                if (s.packageName == pkg) { homePackage = pkg; return }
                // A pop-up over the home screen can keep the app from coming forward.
                val rule = w.interruptions.firstOrNull { it.enabled && holds(it.trigger, s, null) }
                if (rule != null) { respond(rule, s); device.launchApp(pkg); continue }
                if (clock.now() >= deadline) throw Halt("$label did not open in time")
                clock.sleep(config.pollMs)
            }
        }

        /** Apps the workflow is expected to be in, or null when it deliberately roams (no target app, or uses Home). */
        private fun allowedPackages(): Set<String>? {
            val target = w.targetPackage ?: return null
            val out = mutableSetOf(target)
            for (s in w.steps.walk()) {
                when (val a = s.action) {
                    is Action.LaunchApp -> out += a.packageName
                    is Action.System -> when (a.action) {
                        SystemAction.HOME -> return null
                        SystemAction.RECENTS, SystemAction.NOTIFICATIONS -> out += SYSTEM_UI
                        SystemAction.BACK -> Unit
                    }
                    is Action.WaitFor -> (a.condition as? Condition.ForegroundApp)?.let { out += it.packageName }
                    is Action.If -> (a.condition as? Condition.ForegroundApp)?.let { out += it.packageName }
                    else -> Unit
                }
                (s.verify as? Condition.ForegroundApp)?.let { out += it.packageName }
            }
            return out
        }

        // ---- Pacing ----

        /** Honours stop, pause and the time limit. Called before every observation and every input. Returns true if it paused. */
        private suspend fun checkpoint(): Boolean {
            currentCoroutineContext().ensureActive()
            var paused = false
            if (pauseRequested.value) {
                paused = true
                _status.update { it.copy(state = RunState.PAUSED, detail = "Paused") }
                log(LogLevel.INFO, "Paused")
                while (pauseRequested.value) clock.sleep(PAUSE_POLL_MS)
                log(LogLevel.INFO, "Resumed")
                _status.update { it.copy(state = RunState.RUNNING, detail = "") }
            }
            if (w.maxRuntimeMinutes > 0 && clock.now() - startedAt > w.maxRuntimeMinutes * 60_000L)
                throw Halt("Stopped safely: reached the ${w.maxRuntimeMinutes}-minute limit", safeStop = true)
            return paused
        }

        private suspend fun pace(ms: Long) {
            checkpoint()
            if (ms > 0) clock.sleep((ms / speed().coerceIn(0.1f, 10f)).toLong())
        }

        private suspend fun poll() = clock.sleep((config.pollMs / speed().coerceIn(0.5f, 2.5f)).toLong())
    }

    private companion object {
        const val STILL_THRESHOLD = 0.01f
        const val SETTLE_GRACE_MS = 1_000L
        const val FOREIGN_GRACE_MS = 800L
        /** The user may have opened the notification shade to press Stop; do not close it under their finger. */
        const val SHADE_GRACE_MS = 6_000L
        const val WAIT_POLL_MS = 500L
        const val BLIND_MS = 10_000L
        const val PAUSE_POLL_MS = 100L
        const val RECOVERY_SETTLE_MS = 700L
        const val MAX_FAILED_PASSES = 3
        const val SYSTEM_UI = "com.android.systemui"
    }
}
