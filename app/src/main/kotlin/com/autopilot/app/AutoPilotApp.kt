package com.autopilot.app

import android.app.Application
import android.content.Context
import com.autopilot.app.data.RunLogStore
import com.autopilot.app.data.SettingsStore
import com.autopilot.app.data.TemplateStore
import com.autopilot.app.data.WorkflowStore
import com.autopilot.app.data.practiceWorkflow
import com.autopilot.app.platform.Notifications
import com.autopilot.app.platform.ScreenCapture
import com.autopilot.app.run.ElementPicker
import com.autopilot.app.run.RunController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Creates and holds the app's long-lived objects. */
class AutoPilotApp : Application() {
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var settings: SettingsStore private set
    lateinit var workflows: WorkflowStore private set
    lateinit var templates: TemplateStore private set
    lateinit var logs: RunLogStore private set
    lateinit var capture: ScreenCapture private set
    lateinit var runner: RunController private set
    lateinit var picker: ElementPicker private set

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        settings = SettingsStore(this)
        workflows = WorkflowStore(this, ioScope) { listOf(practiceWorkflow()) }
        templates = TemplateStore(this)
        logs = RunLogStore(this, ioScope)
        capture = ScreenCapture(this)
        runner = RunController(this, capture, templates, settings, logs)
        picker = ElementPicker(mainScope, runner)
        ioScope.launch { templates.deleteUnused(workflows.workflows.value) }
    }
}

val Context.autoPilot: AutoPilotApp get() = applicationContext as AutoPilotApp
