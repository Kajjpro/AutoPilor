package com.autopilot.core.model

data class Issue(val stepId: String?, val message: String)

/** Finds problems that would make a run fail, so they surface in the editor instead of mid-run. */
object WorkflowValidator {
    fun validate(w: Workflow, templateExists: (String) -> Boolean): List<Issue> = buildList {
        if (w.name.isBlank()) add(Issue(null, "Give the workflow a name"))
        if (w.steps.none { it.enabled }) add(Issue(null, "Add at least one enabled step"))

        for (s in w.steps.walk().filter { it.enabled }) {
            s.action.targetOrNull()?.let { t -> targetProblem(t, templateExists)?.let { add(Issue(s.id, it)) } }
            s.verify?.let { c -> conditionProblem(c, templateExists)?.let { add(Issue(s.id, "Verification: $it")) } }
            when (val a = s.action) {
                is Action.LaunchApp -> if (a.packageName.isBlank()) add(Issue(s.id, "Choose an app to open"))
                is Action.TypeText -> if (a.text.isEmpty()) add(Issue(s.id, "Enter the text to type"))
                is Action.WaitFor -> packageProblem(a.condition)?.let { add(Issue(s.id, it)) }
                is Action.If -> {
                    packageProblem(a.condition)?.let { add(Issue(s.id, it)) }
                    if (a.then.isEmpty() && a.otherwise.isEmpty()) add(Issue(s.id, "Add a step to one of the branches"))
                }
                is Action.Loop -> {
                    if (a.times < 1) add(Issue(s.id, "Repeat at least once"))
                    if (a.steps.none { it.enabled }) add(Issue(s.id, "Add a step to repeat"))
                }
                else -> Unit
            }
        }
        for (r in w.interruptions.filter { it.enabled }) {
            conditionProblem(r.trigger, templateExists)?.let { add(Issue(null, "Interruption “${r.name}”: $it")) }
            (r.response as? Response.TapElement)?.let { t ->
                targetProblem(t.target, templateExists)?.let { add(Issue(null, "Interruption “${r.name}”: $it")) }
            }
            if (r.trigger is Condition.ScreenChanged) {
                add(Issue(null, "Interruption “${r.name}”: pick an element or app to react to"))
            }
        }
    }

    private fun conditionProblem(c: Condition, exists: (String) -> Boolean): String? =
        c.targetOrNull()?.let { targetProblem(it, exists) } ?: packageProblem(c)

    private fun packageProblem(c: Condition): String? =
        if (c is Condition.ForegroundApp && c.packageName.isBlank()) "choose an app" else null

    private fun targetProblem(t: Selector, exists: (String) -> Boolean): String? = when (t) {
        is Selector.Text -> if (t.query.isBlank()) "Enter the text to look for" else null
        is Selector.ViewId -> if (t.id.isBlank()) "Enter a view id" else null
        is Selector.Image -> when {
            t.templateId.isBlank() -> "Pick an image from a screenshot"
            !exists(t.templateId) -> "The saved image is missing; pick it again"
            else -> null
        }
        is Selector.Point -> if (t.x !in 0f..1f || t.y !in 0f..1f) "The point is outside the screen" else null
    }
}
