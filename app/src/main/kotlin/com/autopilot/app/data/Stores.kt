package com.autopilot.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.Log
import com.autopilot.core.engine.LogEvent
import com.autopilot.core.engine.RunState
import com.autopilot.core.engine.RunStatus
import com.autopilot.core.engine.isActive
import com.autopilot.core.model.Selector
import com.autopilot.core.model.Workflow
import com.autopilot.core.model.WorkflowJson
import com.autopilot.core.model.allTargets
import com.autopilot.core.model.newId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

private const val TAG = "AutoPilot"

private val lineJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** Survives a crash mid-write: the old file stays until the new one is complete. */
private fun File.writeAtomically(text: String) {
    val f = AtomicFile(this)
    val out = f.startWrite()
    try {
        out.write(text.toByteArray())
        f.finishWrite(out)
    } catch (e: Exception) {
        f.failWrite(out)
        throw e
    }
}

/** Workflows, one JSON file each. The in-memory list is the source of truth; writes happen in order in the background. */
class WorkflowStore(context: Context, scope: CoroutineScope, seed: () -> List<Workflow>) {
    private val dir = File(context.filesDir, "workflows")
    private val writes = Channel<() -> Unit>(Channel.UNLIMITED)
    private val _workflows = MutableStateFlow<List<Workflow>>(emptyList())
    val workflows: StateFlow<List<Workflow>> = _workflows.asStateFlow()

    init {
        val firstRun = !dir.exists()
        dir.mkdirs()
        _workflows.value = dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            runCatching { WorkflowJson.decode(AtomicFile(f).readFully().decodeToString()) }
                .onFailure { Log.w(TAG, "Skipping unreadable workflow ${f.name}", it) }.getOrNull()
        }.sortedByDescending { it.updatedAt }
        scope.launch { for (w in writes) runCatching(w).onFailure { Log.e(TAG, "Could not save", it) } }
        if (firstRun) seed().forEach(::save)
    }

    fun get(id: String): Workflow? = _workflows.value.firstOrNull { it.id == id }

    fun save(workflow: Workflow) {
        val w = workflow.copy(updatedAt = System.currentTimeMillis())
        _workflows.update { list -> if (list.any { it.id == w.id }) list.map { if (it.id == w.id) w else it } else listOf(w) + list }
        writes.trySend { file(w.id).writeAtomically(WorkflowJson.encode(w)) }
    }

    fun edit(id: String, transform: (Workflow) -> Workflow) {
        get(id)?.let { save(transform(it)) }
    }

    fun delete(id: String) {
        _workflows.update { list -> list.filterNot { it.id == id } }
        writes.trySend { AtomicFile(file(id)).delete() }
    }

    /** Ids become file names, so an imported file gets a fresh one instead of choosing its own path. */
    fun import(text: String): Workflow = WorkflowJson.decode(text).copy(id = newId()).also(::save)

    private fun file(id: String) = File(dir, "$id.json")
}

@Serializable
data class TemplateInfo(val id: String, val name: String, val frameShortSide: Int, val createdAt: Long)

/** Cropped pictures of elements, used for image matching. */
class TemplateStore(context: Context) {
    private val dir = File(context.filesDir, "templates").apply { mkdirs() }

    fun exists(id: String) = valid(id) && png(id).exists() && meta(id).exists()

    fun get(id: String): TemplateInfo? =
        if (!exists(id)) null else runCatching { lineJson.decodeFromString<TemplateInfo>(meta(id).readText()) }.getOrNull()

    fun bitmap(id: String): Bitmap? = if (valid(id)) BitmapFactory.decodeFile(png(id).path) else null

    /** Which pixels of the picture are its symbol, one byte each, or null if that was not worked out when it was saved. */
    fun marks(id: String): ByteArray? = if (valid(id)) marksFile(id).takeIf { it.exists() }?.let { f -> runCatching { f.readBytes() }.getOrNull() } else null

    fun add(name: String, bitmap: Bitmap, frameShortSide: Int, marks: ByteArray? = null): TemplateInfo {
        val info = TemplateInfo(newId(), name, frameShortSide, System.currentTimeMillis())
        if (marks != null) marksFile(info.id).writeBytes(marks)
        png(info.id).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        meta(info.id).writeAtomically(lineJson.encodeToString(info))
        return info
    }

    /** Removes pictures that no workflow uses any more. Recent ones are kept because an edit may still be in progress. */
    fun deleteUnused(workflows: List<Workflow>) {
        val used = workflows.flatMapTo(HashSet()) { w -> w.allTargets().filterIsInstance<Selector.Image>().map { it.templateId } }
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        dir.listFiles().orEmpty().filter { it.nameWithoutExtension !in used && it.lastModified() < cutoff }.forEach { it.delete() }
    }

    // Ids can arrive in imported workflows; never let one point outside this folder.
    private fun valid(id: String) = id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' }
    private fun png(id: String) = File(dir, "$id.png")
    private fun meta(id: String) = File(dir, "$id.json")
    private fun marksFile(id: String) = File(dir, "$id.marks")
}

@Serializable
data class RunRecord(
    val id: String,
    val workflowName: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val state: RunState = RunState.RUNNING,
    val detail: String = "",
    val completedActions: Int = 0,
    val retries: Int = 0,
    val recoveries: Int = 0,
)

/** Run history: a small summary file plus one line per event, appended as it happens. */
class RunLogStore(context: Context, scope: CoroutineScope) {
    private val dir = File(context.filesDir, "runs").apply { mkdirs() }
    private val writes = Channel<() -> Unit>(Channel.UNLIMITED)
    private val _runs = MutableStateFlow<List<RunRecord>>(emptyList())
    val runs: StateFlow<List<RunRecord>> = _runs.asStateFlow()
    private val _live = MutableStateFlow<List<LogEvent>>(emptyList())
    /** Events of the current or most recent run, oldest first. */
    val live: StateFlow<List<LogEvent>> = _live.asStateFlow()
    private var current: String? = null

    init {
        _runs.value = dir.listFiles { f -> f.name.endsWith(META) }.orEmpty().mapNotNull { f ->
            runCatching { lineJson.decodeFromString<RunRecord>(AtomicFile(f).readFully().decodeToString()) }.getOrNull()
        }.map {
            // Nothing can be running when the process has only just started.
            if (it.state.isActive) it.copy(state = RunState.STOPPED, detail = "Interrupted: Android closed AutoPilot") else it
        }.sortedByDescending { it.startedAt }
        scope.launch { for (w in writes) runCatching(w).onFailure { Log.e(TAG, "Could not write log", it) } }
    }

    fun begin(workflowName: String, startedAt: Long) {
        val r = RunRecord("$startedAt", workflowName, startedAt)
        current = r.id
        _live.value = emptyList()
        _runs.update { listOf(r) + it }
        saveMeta(r)
        prune()
    }

    fun append(e: LogEvent) {
        val id = current ?: return
        _live.update { (it + e).takeLast(MAX_LIVE) }
        writes.trySend { File(dir, "$id.jsonl").appendText(lineJson.encodeToString(e) + "\n") }
    }

    fun end(s: RunStatus) {
        val id = current ?: return
        _runs.update { list ->
            list.map {
                if (it.id != id) it else it.copy(
                    endedAt = s.endedAt, state = s.state, detail = s.detail,
                    completedActions = s.completedActions, retries = s.retries, recoveries = s.recoveries,
                ).also(::saveMeta)
            }
        }
    }

    fun events(id: String): List<LogEvent> {
        val f = File(dir, "$id.jsonl")
        if (!f.exists()) return emptyList()
        return f.useLines { lines -> lines.mapNotNull { runCatching { lineJson.decodeFromString<LogEvent>(it) }.getOrNull() }.toList() }
    }

    fun clear() {
        _runs.value = emptyList()
        _live.value = emptyList()
        writes.trySend { dir.listFiles().orEmpty().forEach { it.delete() } }
    }

    private fun saveMeta(r: RunRecord) { writes.trySend { File(dir, r.id + META).writeAtomically(lineJson.encodeToString(r)) } }

    private fun prune() {
        val old = _runs.value.drop(MAX_RUNS)
        if (old.isEmpty()) return
        _runs.update { it.take(MAX_RUNS) }
        writes.trySend { old.forEach { File(dir, it.id + META).delete(); File(dir, "${it.id}.jsonl").delete() } }
    }

    private companion object {
        const val META = ".meta.json"
        const val MAX_LIVE = 500
        const val MAX_RUNS = 100
    }
}

data class AppSettings(
    val speed: Float = 1f,
    val volumeStops: Boolean = true,
    val selectedWorkflowId: String? = null,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(
        AppSettings(
            speed = prefs.getFloat("speed", 1f),
            volumeStops = prefs.getBoolean("volumeStops", true),
            selectedWorkflowId = prefs.getString("selected", null),
        ),
    )
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun update(transform: (AppSettings) -> AppSettings) {
        _settings.update(transform)
        val s = _settings.value
        prefs.edit().putFloat("speed", s.speed).putBoolean("volumeStops", s.volumeStops).putString("selected", s.selectedWorkflowId).apply()
    }
}
