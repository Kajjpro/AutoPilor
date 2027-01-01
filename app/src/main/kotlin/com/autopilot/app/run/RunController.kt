package com.autopilot.app.run

import android.content.Context
import android.os.SystemClock
import com.autopilot.app.data.RunLogStore
import com.autopilot.app.data.SettingsStore
import com.autopilot.app.data.TemplateStore
import com.autopilot.app.platform.AutoPilotAccessibilityService
import com.autopilot.app.platform.AutomationService
import com.autopilot.app.platform.ControlOverlay
import com.autopilot.app.platform.ScreenCapture
import com.autopilot.app.platform.displaySize
import com.autopilot.app.vision.BitmapFrame
import com.autopilot.app.vision.MlKitTextRecognizer
import com.autopilot.app.vision.SavedImageMatcher
import com.autopilot.core.detect.ElementLocator
import com.autopilot.core.detect.ScreenSnapshot
import com.autopilot.core.engine.AutomationEngine
import com.autopilot.core.engine.DeviceController
import com.autopilot.core.engine.EngineClock
import com.autopilot.core.engine.EngineConfig
import com.autopilot.core.engine.RunState
import com.autopilot.core.engine.RunStatus
import com.autopilot.core.engine.isActive
import com.autopilot.core.model.Bounds
import com.autopilot.core.model.SystemAction
import com.autopilot.core.model.Workflow
import com.autopilot.core.model.WorkflowValidator
import com.autopilot.core.model.requiresCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface StartCheck {
    data object Ready : StartCheck
    data object NeedsAccessibility : StartCheck
    data object NeedsCapture : StartCheck
    data class Invalid(val message: String) : StartCheck
}

/** Connects the engine to the device and is the single place a run is started, paused or stopped. */
class RunController(
    private val context: Context,
    private val capture: ScreenCapture,
    private val templates: TemplateStore,
    private val settings: SettingsStore,
    private val logs: RunLogStore,
) {
    private val service get() = AutoPilotAccessibilityService.instance.value

    private val engine = AutomationEngine(
        device = ServiceDevice(),
        reader = ::readScreen,
        locator = ElementLocator(SavedImageMatcher(templates), MlKitTextRecognizer()),
        clock = object : EngineClock {
            // Wall time for display would jump if the clock is adjusted mid-run; intervals must not.
            private val offset = System.currentTimeMillis() - SystemClock.elapsedRealtime()
            override fun now() = offset + SystemClock.elapsedRealtime()
            override suspend fun sleep(ms: Long) = delay(ms)
        },
        logSink = logs::append,
        config = EngineConfig(
            selfPackage = context.packageName,
            humanOnlyPackages = HUMAN_ONLY,
            waitForPackages = CALL_SCREENS,
        ),
        speed = { settings.settings.value.speed },
    )

    val status: StateFlow<RunStatus> = engine.status

    private val _lastFrame = MutableStateFlow<BitmapFrame?>(null)
    /** The last frame of the automated app, for the dashboard preview. AutoPilot's own screens are left out. */
    val lastFrame: StateFlow<BitmapFrame?> = _lastFrame.asStateFlow()

    private var job: Job? = null
    @Volatile private var stopReason: String? = null
    @Volatile var stoppedByUser = false
        private set

    fun check(workflow: Workflow): StartCheck = when {
        service == null -> StartCheck.NeedsAccessibility
        else -> {
            val issues = WorkflowValidator.validate(workflow, templates::exists)
            when {
                issues.isNotEmpty() -> StartCheck.Invalid(issues.first().message)
                workflow.requiresCapture() && !capture.active.value -> StartCheck.NeedsCapture
                else -> StartCheck.Ready
            }
        }
    }

    fun start(workflow: Workflow) {
        if (!status.value.state.isActive) AutomationService.start(context, workflow.id)
    }

    /** Emergency stop. Takes effect before the next input is sent. */
    fun stop(reason: String? = null) {
        stopReason = reason
        stoppedByUser = reason == null
        job?.cancel()
    }

    fun pause() = engine.pause()
    fun resume() = engine.resume()

    /** How the last run ended. */
    @Volatile var outcome = RunStatus()
        private set

    /** Runs on behalf of [AutomationService]; returns when the run is over. */
    suspend fun execute(workflow: Workflow) = coroutineScope {
        stopReason = null
        stoppedByUser = false
        _lastFrame.value = null
        logs.begin(workflow.name, System.currentTimeMillis())
        val controls = launch(Dispatchers.Main.immediate) { showControls() }
        val run = launch(Dispatchers.Default) { engine.run(workflow) }
        job = run
        try {
            run.join()
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                run.cancel()
                run.join()
                controls.cancel()
                service?.overlay?.hide()
                val end = status.value
                outcome = stopReason?.let { end.copy(state = RunState.FAILED, detail = it) } ?: end
                logs.end(outcome)
                job = null
            }
        }
    }

    private suspend fun showControls() {
        combine(AutoPilotAccessibilityService.instance, status.map { s ->
            (s.detail.ifBlank { s.stepTitle }.ifBlank { "Starting" }) to (s.state == RunState.PAUSED)
        }.distinctUntilChanged()) { svc, s -> svc to s }.collect { (svc, s) ->
            val (text, paused) = s
            svc?.overlay?.show(
                text,
                listOf(
                    ControlOverlay.Button(if (paused) "Resume" else "Pause", 0xFFFFB547.toInt()) { if (paused) resume() else pause() },
                    ControlOverlay.Button("Stop", 0xFFFF7A6B.toInt()) { stop() },
                ),
            )
        }
    }

    /** One observation: what the window contains plus, when capture is on, what it looks like. */
    suspend fun readScreen(): ScreenSnapshot = withContext(Dispatchers.Default) {
        val svc = service ?: error("accessibility access is off")
        val window = svc.readWindow()
        val size = displaySize(svc)
        // Protected windows come through as solid black; treat that as "no picture" instead of matching against it.
        val frame = capture.latest()?.takeUnless { it.signature.isBlack }
        if (frame != null && window.packageName != context.packageName) _lastFrame.value = frame
        ScreenSnapshot(SystemClock.elapsedRealtime(), window.packageName, size.x, size.y, window.nodes, frame, svc.isLocked)
    }

    /** Looks the service up for each call, because Android may reconnect it mid-run. */
    private inner class ServiceDevice : DeviceController {
        private val s get() = service ?: error("accessibility access is off")
        override suspend fun tap(x: Int, y: Int) = s.tap(x, y)
        override suspend fun longPress(x: Int, y: Int, durationMs: Long) = s.longPress(x, y, durationMs)
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = s.swipe(x1, y1, x2, y2, durationMs)
        override suspend fun typeText(text: String, at: Bounds?) = s.typeText(text, at)
        override suspend fun system(action: SystemAction) = s.system(action)
        override suspend fun launchApp(packageName: String) = s.launchApp(packageName)
        override suspend fun uncover() = s.uncover()
    }

    private companion object {
        /** Permission prompts, installs and store purchases are decisions for a person. */
        val HUMAN_ONLY = setOf(
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.packageinstaller", "com.google.android.packageinstaller", "com.samsung.android.packageinstaller",
            "com.miui.packageinstaller", "com.android.vending",
        )
        val CALL_SCREENS = setOf(
            "com.android.incallui", "com.android.server.telecom", "com.google.android.dialer", "com.samsung.android.incallui",
        )
    }
}
