package com.autopilot.app.platform

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.autopilot.app.MainActivity
import com.autopilot.app.PracticeActivity
import com.autopilot.app.autoPilot
import com.autopilot.core.detect.UiNode
import com.autopilot.core.engine.DeviceController
import com.autopilot.core.engine.isActive
import com.autopilot.core.model.Bounds
import com.autopilot.core.model.SystemAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Stands in for the built-in practice screen wherever a package name is expected. */
const val PRACTICE_PACKAGE = "com.autopilot.app.practice"

/** The window in front and everything readable in it. */
data class WindowContent(val packageName: String?, val nodes: List<UiNode>)

/** Reads the screen and performs gestures. Idle unless a workflow is running or the user is picking an element. */
class AutoPilotAccessibilityService : AccessibilityService(), DeviceController {
    lateinit var overlay: ControlOverlay
        private set

    override fun onServiceConnected() {
        overlay = ControlOverlay(this)
        autoPilot.capture.ownControls = { overlay.bounds() }
        _instance.value = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private fun disconnect() {
        if (_instance.value !== this) return
        _instance.value = null
        autoPilot.capture.ownControls = { null }
        overlay.hide()
        // Without this service nothing can be tapped or verified.
        autoPilot.runner.stop("Accessibility access was turned off")
    }

    // Window events keep the framework's node cache fresh; the engine polls, so nothing else is needed here.
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    /** Volume down is a hardware emergency stop that works whatever is on screen. */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val app = autoPilot
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN || !app.settings.settings.value.volumeStops) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (!app.runner.status.value.state.isActive) return false
            app.runner.stop()
            swallowKeyUp = true
            return true
        }
        return swallowKeyUp.also { swallowKeyUp = false }
    }

    private var swallowKeyUp = false

    val isLocked: Boolean get() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    // ---- Reading ----

    /** The window the user is working in, never AutoPilot's own floating controls. */
    private fun contentRoot(): AccessibilityNodeInfo? =
        rootInActiveWindow?.takeUnless { it.window?.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            ?: windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root

    suspend fun readWindow(): WindowContent = withContext(Dispatchers.Default) {
        val root = contentRoot() ?: return@withContext WindowContent(null, emptyList())
        val screen = displaySize(this@AutoPilotAccessibilityService)
        val nodes = ArrayList<UiNode>(128)
        collect(root, Rect(0, 0, screen.x, screen.y), enabled = true, depth = 0, out = nodes)
        var pkg = root.packageName?.toString()
        if (pkg == packageName && PracticeActivity.inFront) pkg = PRACTICE_PACKAGE
        WindowContent(pkg, nodes)
    }

    private fun collect(node: AccessibilityNodeInfo, screen: Rect, enabled: Boolean, depth: Int, out: MutableList<UiNode>) {
        if (out.size >= MAX_NODES || depth > MAX_DEPTH || !node.isVisibleToUser) return
        val on = enabled && node.isEnabled
        val r = Rect().also(node::getBoundsInScreen)
        if (r.intersect(screen) && !r.isEmpty) {
            out += UiNode(
                text = if (node.isPassword) null else node.text?.toString(),
                contentDescription = node.contentDescription?.toString() ?: node.hintText?.toString(),
                viewId = node.viewIdResourceName,
                className = node.className?.toString(),
                bounds = Bounds(r.left, r.top, r.right, r.bottom),
                clickable = node.isClickable,
                enabled = on,
                editable = node.isEditable,
                password = node.isPassword,
            )
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, screen, on, depth + 1, out) }
    }

    // ---- Acting ----

    override suspend fun tap(x: Int, y: Int) = press(x, y, TAP_MS)

    override suspend fun longPress(x: Int, y: Int, durationMs: Long) = press(x, y, durationMs)

    private suspend fun press(x: Int, y: Int, durationMs: Long): Boolean {
        overlay.stepAside(x, y)
        return gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, durationMs)
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        overlay.stepAside(x1, y1)
        return gesture(Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }, durationMs)
    }

    private suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val duration = durationMs.coerceIn(1, GestureDescription.getMaxGestureDuration())
        val description = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
        val accepted = dispatchGesture(description, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            // Happens when the user touches the screen at the same moment.
            override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!accepted && cont.isActive) cont.resume(false)
    }

    override suspend fun typeText(text: String, at: Bounds?): Boolean = withContext(Dispatchers.Default) {
        val root = contentRoot() ?: return@withContext false
        val field = if (at == null) root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) else editableAt(root, at.centerX, at.centerY)
        if (field == null || !field.isEditable || field.isPassword) return@withContext false
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        field.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) },
        )
    }

    private fun editableAt(node: AccessibilityNodeInfo, x: Int, y: Int): AccessibilityNodeInfo? {
        for (i in 0 until node.childCount) node.getChild(i)?.let { c -> editableAt(c, x, y)?.let { return it } }
        return node.takeIf { it.isEditable && Rect().also(it::getBoundsInScreen).contains(x, y) }
    }

    override suspend fun system(action: SystemAction): Boolean = performGlobalAction(
        when (action) {
            SystemAction.BACK -> GLOBAL_ACTION_BACK
            SystemAction.HOME -> GLOBAL_ACTION_HOME
            SystemAction.RECENTS -> GLOBAL_ACTION_RECENTS
            SystemAction.NOTIFICATIONS -> GLOBAL_ACTION_NOTIFICATIONS
        },
    )

    override suspend fun launchApp(packageName: String): Boolean {
        val intent = if (packageName == PRACTICE_PACKAGE) Intent(this, PracticeActivity::class.java)
        else packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    override suspend fun uncover() = overlay.uncover()

    fun openAutoPilot() = startActivity(
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )

    companion object {
        private const val TAP_MS = 90L
        private const val MAX_NODES = 2500
        private const val MAX_DEPTH = 60
        private val _instance = MutableStateFlow<AutoPilotAccessibilityService?>(null)
        /** The connected service, or null while accessibility access is off. */
        val instance: StateFlow<AutoPilotAccessibilityService?> = _instance.asStateFlow()

        /** Enabled in system settings, whether or not Android has connected it yet. */
        fun isEnabled(context: Context): Boolean {
            val me = ComponentName(context, AutoPilotAccessibilityService::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
