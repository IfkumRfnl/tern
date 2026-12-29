// Behaviour after T3 Code apps/mobile/src/features/settings/scheduledTaskDraft.ts and packages/client-runtime/src/
// scheduledTaskTemplates.ts, scheduledTaskSendMode.ts, scheduledTaskWebhook.ts, scheduledTaskTimeZone.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.tasks

import androidx.compose.runtime.Immutable
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How a run gives its prompt to the one thread it goes on with. */
enum class SendMode(val wire: String, val title: String, val about: String) {
    Queue("queue", "Queue", "Waits for the current turn to finish, then starts a new turn."),
    Auto("auto", "Steer or start", "Steers the current turn when it can take new input. Otherwise works like Queue, which starts a new turn when the thread is idle."),
}

internal const val WEBHOOK_PROMPT = "Handle this webhook:\n{{body}}"

/** Where to start from while there are no tasks. */
enum class TaskExample(val title: String, val prompt: String, val badge: String, val schedule: Schedule) {
    Dependencies("Nightly dependency check", "Update outdated dependencies and open a PR if tests pass.", "Daily at 02:00", Schedule.Daily("02:00", emptySet())),
    Issues("Triage new issues", "Label and summarize issues opened since yesterday.", "Weekdays at 09:30", Schedule.Daily("09:30")),
    Flaky("Watch flaky tests", "Rerun the flaky suite and report tests that failed twice.", "Every 6 hours", Schedule.Every(360)),
    ;

    /** In place of a task's id on the way to its page. */
    val route: String get() = "example:$name"

    companion object {
        fun of(route: String): TaskExample? = entries.firstOrNull { it.route == route }
    }
}

/** The next full hour of [zone]'s clock, always ahead. */
internal fun nextHour(now: Instant, zone: ZoneId): Instant {
    val next = now.atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1)
    // Where the clock jumps by half an hour the hour may not begin at :00.
    return (if (next.minute == 0) next else next.truncatedTo(ChronoUnit.HOURS).plusHours(1)).toInstant()
}

/** A task as it is being written. [before]: the one that is changed. */
@Immutable
data class TaskDraft(
    val environmentId: String,
    val before: Task? = null,
    val title: String = "",
    val prompt: String = "",
    val on: Boolean = true,
    val schedule: Schedule = Schedule.Daily(),
    val projectId: String = "",
    val mode: ThreadMode = ThreadMode.New,
    val threadId: String? = null,
    val work: WorkIn = WorkIn.Worktree(""),
    val model: TaskModel? = null,
    val send: SendMode = SendMode.Queue,
    val gate: String = "",
) {
    /** Why it cannot be saved; null when it can. */
    val missing: String?
        get() = when {
            title.isBlank() -> "It needs a name"
            prompt.isBlank() -> "It needs a prompt"
            projectId.isEmpty() -> "Choose a project"
            model == null -> "Choose a model"
            work is WorkIn.Worktree && work.base.isBlank() -> "Choose a branch to start from"
            work is WorkIn.Existing && work.path.isBlank() -> "It needs the folder's path"
            schedule is Schedule.Daily && !Regex("^([01]?\\d|2[0-3]):[0-5]\\d$").matches(schedule.time) -> "Choose a time"
            schedule is Schedule.Every && schedule.minutes < 1 -> "At least a minute between runs"
            schedule is Schedule.Once && schedule.at.isBefore(Instant.now()) && before?.schedule != schedule -> "That time has passed"
            schedule is Schedule.Webhook && schedule.filters.any { !Regex("^(body|headers|query)(\\.\\s*[^.\\s][^.]*)*$").matches(it.path) } -> "A filter begins with body, headers or query"
            schedule is Schedule.Webhook && schedule.filters.any { it.op == "in" && it.value.isBlank() } -> "A filter has no values"
            else -> null
        }

    /** Leaves the thread but keeps the mode; new threads stay out of the shared folder. */
    fun unbound(): TaskDraft = if (threadId == null) this else copy(threadId = null, work = if (work == WorkIn.Project) WorkIn.Worktree("") else work)

    fun inMode(to: ThreadMode): TaskDraft = (if (to == ThreadMode.New) unbound() else this).copy(mode = to)

    /** Back in the task's own project, its saved thread and workspace return. */
    fun inProject(id: String): TaskDraft = when {
        id == projectId -> this
        id == before?.projectId -> copy(projectId = id, threadId = before.threadId, work = before.work).let { if (mode == ThreadMode.New) it.unbound() else it }
        else -> unbound().copy(projectId = id).let { if (it.work == WorkIn.Project) it else it.copy(work = WorkIn.Worktree("", (it.work as? WorkIn.Worktree)?.fromOrigin ?: true)) }
    }

    /**
     * On [live], what the machine has now: what was not touched here follows a change made elsewhere (T3 9ce6ddd90,
     * scheduledTaskDraftRebase.ts). The project, the thread and the folder go together.
     */
    fun rebased(live: Task): TaskDraft {
        val was = before ?: return this
        val now = of(live)
        val sameSchedule = schedule == was.schedule
        val samePlace = projectId == was.projectId && mode == was.mode && threadId == was.threadId && work == was.work
        val sameModel = model != null && model.instanceId == was.instanceId && model.model == was.model
        return copy(
            // A webhook is sent as what differs from the one that was opened.
            before = if (sameSchedule) live else live.copy(schedule = was.schedule),
            title = if (title == was.title) now.title else title, prompt = if (prompt == was.prompt) now.prompt else prompt, on = if (on == was.on) now.on else on,
            schedule = if (sameSchedule) now.schedule else schedule,
            projectId = if (samePlace) now.projectId else projectId, mode = if (samePlace) now.mode else mode, threadId = if (samePlace) now.threadId else threadId, work = if (samePlace) now.work else work,
            model = if (sameModel) now.model else model, send = if (send == was.send) now.send else send, gate = if (gate == was.gate) now.gate else gate,
        )
    }

    /**
     * [live]: how the machine has the task now. A webhook's filters and keys that were not touched are left out for the
     * machine to keep, unless the task was no webhook when it was opened or is none now: then nothing is there to keep.
     */
    private fun encodeSchedule(live: Schedule?): JsonObject {
        if (schedule !is Schedule.Webhook) return schedule.encode()
        val opened = before?.schedule as? Schedule.Webhook
        // A signature that was changed elsewhere stays.
        val whole = (if (live is Schedule.Webhook) schedule.copy(raw = live.raw) else schedule).encode()
        if (live != null && (opened == null || live !is Schedule.Webhook)) return whole
        val was = opened ?: Schedule.Webhook()
        return JsonObject(whole.filterKeys {
            when (it) {
                "filters" -> schedule.filters != was.filters
                "dedupe" -> schedule.replayKey != was.replayKey || schedule.coalesceKey != was.coalesceKey || schedule.window != was.window
                else -> true
            }
        })
    }

    /** [gates]: the machine knows gate scripts. */
    fun encode(live: Schedule? = before?.schedule, gates: Boolean = false): JsonObject = buildJsonObject {
        put("commandId", "command-${UUID.randomUUID()}")
        before?.let {
            put("id", it.id)
            put("requireExisting", true)
        }
        put("title", title.trim())
        put("prompt", prompt.trim())
        put("enabled", on)
        put("schedule", encodeSchedule(live))
        if (send != (before?.send ?: SendMode.Queue)) put("sendMode", send.wire)
        if (gates) put("gateScript", gate.trim().ifEmpty { null })
        put("projectId", projectId)
        put("threadMode", mode.wire)
        if (mode != ThreadMode.New && threadId != null) put("threadId", threadId)
        else if (before?.threadId != null) put("unbindThread", true)
        put("workspaceStrategy", buildJsonObject {
            when (work) {
                WorkIn.Project -> put("type", "root")
                is WorkIn.Worktree -> {
                    put("type", "worktree")
                    put("baseRef", work.base.trim())
                    put("startFromOrigin", work.fromOrigin)
                }
                is WorkIn.Existing -> {
                    put("type", "existing_worktree")
                    // Exactly as it is, edge spaces too: a folder may end in one (T3 #47733).
                    put("worktreePath", work.path)
                }
            }
        })
        val same = before?.takeIf { model != null && it.instanceId == model.instanceId && it.model == model.model }
        put("modelSelection", (same?.raw?.get("modelSelection") as? JsonObject) ?: buildJsonObject {
            put("instanceId", model?.instanceId.orEmpty())
            put("model", model?.model.orEmpty())
        })
        put("runtimeMode", before?.raw?.get("runtimeMode") ?: JsonPrimitive("full-access"))
        put("interactionMode", before?.raw?.get("interactionMode") ?: JsonPrimitive("default"))
    }

    companion object {
        fun of(t: Task) = TaskDraft(t.environmentId, t, t.title, t.prompt, t.on, t.schedule, t.projectId, t.mode, t.threadId, t.work, TaskModel(t.instanceId, t.model, t.model, ""), t.send, t.gate)
    }
}
