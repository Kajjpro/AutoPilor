package com.autopilot.core.model

enum class Branch { BODY, THEN, ELSE }

/** Where a step lives: the top level when [parentId] is null, otherwise a branch of an If or Loop. */
data class Slot(val parentId: String?, val branch: Branch)

sealed interface EditorRow {
    val depth: Int

    data class StepRow(val step: Step, override val depth: Int, val number: String, val isFirst: Boolean, val isLast: Boolean) : EditorRow
    data class BranchRow(val slot: Slot, val label: String, override val depth: Int) : EditorRow
    data class AddRow(val slot: Slot, override val depth: Int) : EditorRow
}

/** Pure, immutable edits on the nested step list. */
object WorkflowTree {

    fun find(steps: List<Step>, id: String): Step? = steps.walk().firstOrNull { it.id == id }

    fun update(steps: List<Step>, id: String, transform: (Step) -> Step): List<Step> =
        steps.map { s -> if (s.id == id) transform(s) else s.mapChildren { update(it, id, transform) } }

    fun remove(steps: List<Step>, id: String): List<Step> =
        steps.filterNot { it.id == id }.map { s -> s.mapChildren { remove(it, id) } }

    fun append(steps: List<Step>, slot: Slot, step: Step): List<Step> {
        val parent = slot.parentId ?: return steps + step
        return update(steps, parent) { p ->
            when (val a = p.action) {
                is Action.If ->
                    if (slot.branch == Branch.ELSE) p.copy(action = a.copy(otherwise = a.otherwise + step))
                    else p.copy(action = a.copy(then = a.then + step))
                is Action.Loop -> p.copy(action = a.copy(steps = a.steps + step))
                else -> p
            }
        }
    }

    /** Moves a step up (-1) or down (+1) among its siblings. */
    fun move(steps: List<Step>, id: String, by: Int): List<Step> {
        val i = steps.indexOfFirst { it.id == id }
        if (i < 0) return steps.map { s -> s.mapChildren { move(it, id, by) } }
        val to = (i + by).coerceIn(0, steps.lastIndex)
        return steps.toMutableList().apply { add(to, removeAt(i)) }
    }

    fun duplicate(steps: List<Step>, id: String): List<Step> = steps.flatMap { s ->
        if (s.id == id) listOf(s, s.withNewIds()) else listOf(s.mapChildren { duplicate(it, id) })
    }

    fun rows(steps: List<Step>): List<EditorRow> = buildList { addRows(steps, Slot(null, Branch.BODY), 0, "") }

    private fun MutableList<EditorRow>.addRows(steps: List<Step>, slot: Slot, depth: Int, prefix: String) {
        steps.forEachIndexed { i, s ->
            val number = "$prefix${i + 1}"
            add(EditorRow.StepRow(s, depth, number, i == 0, i == steps.lastIndex))
            when (val a = s.action) {
                is Action.If -> {
                    val then = Slot(s.id, Branch.THEN)
                    val otherwise = Slot(s.id, Branch.ELSE)
                    add(EditorRow.BranchRow(then, "Then", depth + 1))
                    addRows(a.then, then, depth + 1, "$number.")
                    add(EditorRow.BranchRow(otherwise, "Otherwise", depth + 1))
                    addRows(a.otherwise, otherwise, depth + 1, "$number.")
                }
                is Action.Loop -> {
                    val body = Slot(s.id, Branch.BODY)
                    add(EditorRow.BranchRow(body, "Repeat", depth + 1))
                    addRows(a.steps, body, depth + 1, "$number.")
                }
                else -> Unit
            }
        }
        add(EditorRow.AddRow(slot, depth))
    }

    private fun Step.mapChildren(f: (List<Step>) -> List<Step>): Step = when (val a = action) {
        is Action.If -> copy(action = a.copy(then = f(a.then), otherwise = f(a.otherwise)))
        is Action.Loop -> copy(action = a.copy(steps = f(a.steps)))
        else -> this
    }

    fun Step.withNewIds(): Step = copy(id = newId()).mapChildren { list -> list.map { it.withNewIds() } }
}
