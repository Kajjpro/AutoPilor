package com.autopilot.core

import com.autopilot.core.model.*
import com.autopilot.core.model.WorkflowTree.withNewIds
import org.junit.Assert.*
import org.junit.Test

class ModelTest {
    private val leafA = Step(id = "a", action = Action.Delay(1))
    private val leafB = Step(id = "b", action = Action.Delay(2))
    private val branch = Step(id = "if", action = Action.If(visible("X"), listOf(leafA), listOf(leafB)))
    private val tail = Step(id = "t", action = Action.Delay(3))

    @Test fun `json round trip keeps every type`() {
        val w = Workflow(
            name = "All", targetPackage = APP,
            steps = listOf(
                branch, Step(action = Action.LongPress(Selector.Image("id", "n", region = RelRect(0f, 0f, 1f, .5f)))),
                Step(action = Action.Swipe(RelPoint(.5f, .8f), RelPoint(.5f, .2f)), verify = Condition.ScreenChanged(.1f)),
                Step(action = Action.TypeText("hi", Selector.ViewId("x"))), Step(action = Action.WaitForTransition()),
                Step(action = Action.Loop(2, Condition.ForegroundApp("p"), listOf(Step(action = Action.System(SystemAction.BACK))))),
                Step(action = Action.LaunchApp("p", "P")), Step(action = Action.Stop(false, "m")),
                Step(action = Action.WaitFor(Condition.ElementGone(Selector.Point(.1f, .2f)))),
            ),
            interruptions = listOf(InterruptionRule(name = "r", trigger = visible("Ad"), response = Response.PressBack), InterruptionRule(name = "s", trigger = visible("Q"), response = Response.StopSafely("x"))),
        )
        assertEquals(w, WorkflowJson.decode(WorkflowJson.encode(w)))
    }

    @Test fun `opens workflows saved by version 1_0`() {
        val old = """{"id":"x","name":"Old","steps":[{"id":"s","action":{"type":"tap","target":{"type":"image","templateId":"t","templateName":"Image","occurrence":0,"region":null,"minConfidence":null}}}],"repeatCount":0}"""
        val w = WorkflowJson.decode(old)
        assertEquals(0L, w.stepDelayMs)
        assertFalse(((w.steps[0].action as Action.Tap).target as Selector.Image).anyBackground)
    }

    @Test(expected = IllegalArgumentException::class) fun `rejects junk`() { WorkflowJson.decode("{\"steps\": 4}") }

    @Test fun `tree edits reach nested steps`() {
        val steps = listOf(branch, tail)
        assertEquals(99L, (WorkflowTree.find(WorkflowTree.update(steps, "b") { it.copy(action = Action.Delay(99)) }, "b")!!.action as Action.Delay).durationMs)
        assertNull(WorkflowTree.find(WorkflowTree.remove(steps, "a"), "a"))
        assertEquals(listOf("t", "if"), WorkflowTree.move(steps, "t", -1).map { it.id })
        assertEquals(steps, WorkflowTree.move(steps, "if", -1))
        val added = WorkflowTree.append(steps, Slot("if", Branch.ELSE), Step(id = "n", action = Action.Delay(1)))
        assertEquals(listOf("b", "n"), ((added[0].action) as Action.If).otherwise.map { it.id })
        val dup = WorkflowTree.duplicate(steps, "if")
        assertEquals(3, dup.size)
        assertEquals(dup.walk().count(), dup.walk().map { it.id }.toSet().size)
        assertNotEquals("if", branch.withNewIds().id)
    }

    @Test fun `rows carry depth and numbering`() {
        val rows = WorkflowTree.rows(listOf(branch, tail))
        assertEquals(listOf("1", "1.1", "1.1", "2"), rows.filterIsInstance<EditorRow.StepRow>().map { it.number })
        assertEquals(3, rows.filterIsInstance<EditorRow.AddRow>().size)
    }

    @Test fun validation() {
        fun issues(w: Workflow) = WorkflowValidator.validate(w) { it == "ok" }.map { it.message }
        assertTrue(issues(flow(tap("Go"))).isEmpty())
        assertEquals(1, issues(flow()).size)
        assertEquals(1, issues(flow(tap(""))).size)
        assertTrue(issues(flow(Step(action = Action.Tap(Selector.Image("ok"))))).isEmpty())
        assertEquals(1, issues(flow(Step(action = Action.Tap(Selector.Image("lost"))))).size)
        assertEquals(1, issues(flow(Step(action = Action.Loop()))).size)
    }
}
