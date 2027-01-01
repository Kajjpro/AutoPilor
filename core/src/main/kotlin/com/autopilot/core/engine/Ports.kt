package com.autopilot.core.engine

import com.autopilot.core.detect.ScreenSnapshot
import com.autopilot.core.model.Bounds
import com.autopilot.core.model.SystemAction
import kotlinx.serialization.Serializable

/** Performs input on the device. Every call returns whether Android reported success. */
interface DeviceController {
    suspend fun tap(x: Int, y: Int): Boolean
    suspend fun longPress(x: Int, y: Int, durationMs: Long): Boolean
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean
    /** Sets text on the editable field at [at], or on the focused field. */
    suspend fun typeText(text: String, at: Bounds?): Boolean
    suspend fun system(action: SystemAction): Boolean
    suspend fun launchApp(packageName: String): Boolean
    /** Moves AutoPilot's own floating controls, which may be covering what a workflow is looking for. */
    suspend fun uncover() {}
}

fun interface ScreenReader {
    suspend fun read(): ScreenSnapshot
}

/** Time is injected so tests run instantly and deterministically. */
interface EngineClock {
    fun now(): Long
    suspend fun sleep(ms: Long)
}

@Serializable
enum class LogLevel { INFO, ACTION, SUCCESS, WARNING, ERROR }

@Serializable
data class LogEvent(val timeMs: Long, val level: LogLevel, val message: String, val stepId: String? = null)

fun interface LogSink {
    fun log(event: LogEvent)
}
