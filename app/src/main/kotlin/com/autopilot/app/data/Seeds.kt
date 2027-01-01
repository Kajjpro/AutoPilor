package com.autopilot.app.data

import com.autopilot.app.platform.PRACTICE_PACKAGE
import com.autopilot.core.model.Action
import com.autopilot.core.model.Condition
import com.autopilot.core.model.InterruptionRule
import com.autopilot.core.model.Response
import com.autopilot.core.model.Selector
import com.autopilot.core.model.Step
import com.autopilot.core.model.Workflow

private fun text(s: String) = Selector.Text(s)
private fun visible(s: String) = Condition.ElementVisible(text(s))

/** Runs against the built-in practice screen, so a new user can see everything work before automating a real app. */
fun practiceWorkflow() = Workflow(
    name = "Practice run",
    description = "Plays the built-in practice screen: starts a level, dismisses a pop-up, and collects three coins.",
    targetPackage = PRACTICE_PACKAGE,
    targetLabel = "Practice screen",
    steps = listOf(
        Step(action = Action.Tap(text("Start level")), verify = Condition.ScreenChanged()),
        Step(action = Action.WaitForTransition()),
        Step(
            action = Action.Loop(
                times = 6, until = visible("3 of 3 coins"),
                steps = listOf(Step(action = Action.Tap(text("Collect coin")), verify = Condition.ScreenChanged())),
            ),
        ),
        Step(action = Action.Tap(text("Finish")), verify = visible("Level complete")),
    ),
    interruptions = listOf(
        InterruptionRule(name = "Rating pop-up", trigger = visible("Enjoying the practice?"), response = Response.TapElement(text("Not now"))),
    ),
)
