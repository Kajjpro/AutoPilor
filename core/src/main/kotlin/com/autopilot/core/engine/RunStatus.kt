package com.autopilot.core.engine

import com.autopilot.core.detect.Detection

enum class RunState { IDLE, RUNNING, PAUSED, RECOVERING, COMPLETED, STOPPED, FAILED }

val RunState.isActive: Boolean get() = this == RunState.RUNNING || this == RunState.PAUSED || this == RunState.RECOVERING

data class RunStatus(
    val state: RunState = RunState.IDLE,
    val workflowId: String? = null,
    val workflowName: String = "",
    val stepId: String? = null,
    val stepTitle: String = "",
    val detail: String = "",
    val iteration: Int = 0,
    val totalIterations: Int = 0,
    val completedActions: Int = 0,
    val retries: Int = 0,
    val recoveries: Int = 0,
    val lastDetection: Detection? = null,
    val screenWidth: Int = 0,
    val screenHeight: Int = 0,
    val startedAt: Long = 0,
    val endedAt: Long? = null,
)
