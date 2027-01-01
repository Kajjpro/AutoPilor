package com.autopilot.core

import com.autopilot.core.detect.*
import com.autopilot.core.engine.*
import com.autopilot.core.model.*

const val APP = "com.example.app"
const val SELF = "com.autopilot.app"

class FakeClock : EngineClock {
    var time = 0L
    override fun now() = time
    override suspend fun sleep(ms: Long) {
        kotlinx.coroutines.yield()
        time += ms.coerceAtLeast(1)
    }
}

class FakeFrame(override val id: Long, val luma: Int = 0, override val width: Int = 540, override val height: Int = 960) : ScreenFrame {
    override val signature = FrameSignature.sample(width, height) { _, _ -> luma }
}

fun node(text: String, x: Int, y: Int, w: Int = 200, h: Int = 80, enabled: Boolean = true, id: String? = null, editable: Boolean = false, password: Boolean = false) =
    UiNode(text = text, viewId = id, bounds = Bounds(x, y, x + w, y + h), clickable = true, enabled = enabled, editable = editable, password = password)

/** A scripted phone. [onTap] and [nodes] let each test describe how the app reacts over time. */
class FakeDevice(val clock: FakeClock) : DeviceController, ScreenReader {
    var pkg: String? = APP
    var nodes: () -> List<UiNode> = { emptyList() }
    var frame: () -> ScreenFrame? = { null }
    var locked = false
    var onTap: (UiNode?) -> Unit = {}
    var onSystem: (SystemAction) -> Unit = {}
    var onLaunch: (String) -> Unit = { pkg = it }
    val taps = mutableListOf<String?>()
    val tapPoints = mutableListOf<Pair<Int, Int>>()
    val typed = mutableListOf<String>()
    val system = mutableListOf<SystemAction>()
    val launched = mutableListOf<String>()

    var uncovered = 0
    override suspend fun uncover() { uncovered++ }
    override suspend fun read() = ScreenSnapshot(clock.now(), pkg, 1080, 1920, nodes(), frame(), locked)
    override suspend fun tap(x: Int, y: Int): Boolean {
        val n = nodes().firstOrNull { it.bounds.contains(x, y) }
        taps += n?.text; tapPoints += x to y
        onTap(n)
        return true
    }
    override suspend fun longPress(x: Int, y: Int, durationMs: Long) = tap(x, y)
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = true
    override suspend fun typeText(text: String, at: Bounds?): Boolean { typed += text; return true }
    override suspend fun system(action: SystemAction): Boolean { system += action; onSystem(action); return true }
    override suspend fun launchApp(packageName: String): Boolean { launched += packageName; onLaunch(packageName); return true }
}

class Rig(images: ImageMatcher = ImageMatcher { _, _ -> emptyList() }, ocr: TextRecognizer = TextRecognizer { emptyList() }, speed: Float = 1f) {
    val clock = FakeClock()
    val device = FakeDevice(clock)
    val logs = mutableListOf<LogEvent>()
    val engine = AutomationEngine(
        device, device, ElementLocator(images, ocr), clock, { logs += it },
        EngineConfig(SELF, humanOnlyPackages = setOf("com.android.permissioncontroller"), waitForPackages = setOf("com.android.incallui")),
    ) { speed }
}

fun tap(text: String, verify: Condition? = null, policy: StepPolicy = StepPolicy()) =
    Step(action = Action.Tap(Selector.Text(text)), verify = verify, policy = policy)

fun visible(text: String) = Condition.ElementVisible(Selector.Text(text))
fun flow(vararg steps: Step, target: String? = null) = Workflow(name = "t", steps = steps.toList(), targetPackage = target)
