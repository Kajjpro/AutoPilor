package com.autopilot.core.engine

import kotlin.math.abs

/** Blocks a second tap on the same spot until enough time has passed for the first one to take effect. */
class TapGuard(private val minIntervalMs: Long, private val radiusPx: Int) {
    private var lastX = 0
    private var lastY = 0
    private var lastAt: Long? = null

    /** How long to wait before a tap at this spot is allowed; 0 when it is fine now. */
    fun remaining(x: Int, y: Int, now: Long): Long {
        val at = lastAt ?: return 0
        if (abs(x - lastX) > radiusPx || abs(y - lastY) > radiusPx) return 0
        return (at + minIntervalMs - now).coerceAtLeast(0)
    }

    fun record(x: Int, y: Int, now: Long) {
        lastX = x; lastY = y; lastAt = now
    }
}
