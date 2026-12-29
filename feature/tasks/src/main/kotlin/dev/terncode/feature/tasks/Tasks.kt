package dev.terncode.feature.tasks

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.asText
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.int
import dev.terncode.calls.items
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One request a webhook lets through: [op] is equals, notEquals, startsWith, in or exists. */
@Immutable
data class Filter(val path: String, val op: String, val value: String)

/** When a task runs. */
@Immutable
sealed interface Schedule {
    /** [time] is HH:MM on the machine's clock. [days] from Sunday 0; empty for every day. */
    data class Daily(val time: String = "09:00", val days: Set<Int> = setOf(1, 2, 3, 4, 5)) : Schedule
    data class Every(val minutes: Long = 15) : Schedule
    data class Once(val at: Instant) : Schedule

    /** [raw] keeps the signature, which is set up elsewhere. */
    data class Webhook(val filters: List<Filter> = emptyList(), val maxAge: Int? = null, val replayKey: String = "", val coalesceKey: String = "", val window: Int? = null, val raw: JsonObject? = null) : Schedule

    fun words(zone: ZoneId, now: ZonedDateTime = ZonedDateTime.now()): String = when (this) {
        is Daily -> "$time ${daysWords(days)}"
        is Every -> if (minutes % 1440 == 0L) (if (minutes == 1440L) "Every day" else "Every ${minutes / 1440} days") else if (minutes % 60 == 0L) (if (minutes == 60L) "Every hour" else "Every ${minutes / 60} hours") else if (minutes == 1L) "Every minute" else "Every $minutes minutes"
        is Once -> "Once, ${whenWords(at, zone, now)}"
        is Webhook -> "On webhook"
    }

    fun encode(): JsonObject = when (this) {
        is Daily -> buildJsonObject {
            put("type", "fixed_time")
            put("timeOfDay", time)
            if (days.isNotEmpty() && days.size < 7) put("weekdays", buildJsonArray { days.sorted().forEach { add(it) } })
        }
        is Every -> buildJsonObject {
            put("type", "interval")
            put("everyMs", minutes * 60_000)
        }
        is Once -> buildJsonObject {
            put("type", "once")
            put("runAt", DateTimeFormatter.ISO_INSTANT.format(at))
        }
        is Webhook -> buildJsonObject {
            put("type", "webhook")
            (raw?.get("signature") as? JsonObject)?.let { put("signature", it) }
            put("maxDeliveryAgeMinutes", maxAge?.let { JsonPrimitive(it) } ?: JsonNull)
            // Left out it would stay as it was.
            put("dedupe", buildJsonObject {
                if (replayKey.isNotEmpty()) put("replayKey", replayKey)
                if (coalesceKey.isNotEmpty()) put("coalesceKey", coalesceKey)
                if (coalesceKey.isNotEmpty() && window != null) put("coalesceWindowSeconds", window)
            })
            put("filters", buildJsonArray {
                for (f in filters) add(buildJsonObject {
                    put("path", f.path)
                    put("op", f.op)
                    if (f.op == "in") put("value", buildJsonArray { f.value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) } })
                    else if (f.op != "exists") put("value", f.value)
                })
            })
        }
    }

    companion object {
        fun of(s: JsonElement?): Schedule? = when (s.text("type")) {
            "fixed_time" -> Daily(s.words("timeOfDay").let { if (it.length == 4) "0$it" else it }, s.list("weekdays").mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.content?.toIntOrNull() })
            "interval" -> Every(maxOf(1, (s.long("everyMs") ?: 60_000) / 60_000))
            "once" -> runCatching { Instant.parse(s.words("runAt")) }.recoverCatching { java.time.OffsetDateTime.parse(s.words("runAt")).toInstant() }.getOrNull()?.let { Once(it) }
            "webhook" -> Webhook(
                s.list("filters").map { f -> Filter(f.words("path"), f.words("op"), f["value"].asText ?: f.list("value").mapNotNull { it.asText }.joinToString(", ")) },
                s.long("maxDeliveryAgeMinutes")?.toInt(), s["dedupe"].words("replayKey"), s["dedupe"].words("coalesceKey"), s["dedupe"].long("coalesceWindowSeconds")?.toInt(), s as? JsonObject,
            )
            else -> null
        }
    }
}

internal fun daysWords(days: Set<Int>): String = when {
    days.isEmpty() || days.size == 7 -> "every day"
    days == setOf(1, 2, 3, 4, 5) -> "on weekdays"
    days == setOf(0, 6) -> "on weekends"
    else -> "on " + days.sortedBy { (it + 6) % 7 }.joinToString(", ") { DAYS[it] }
}

internal val DAYS = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

private val Clock = DateTimeFormatter.ofPattern("HH:mm")
private val Day = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

internal fun whenWords(at: Instant, zone: ZoneId, now: ZonedDateTime = ZonedDateTime.now()): String {
    val t = at.atZone(zone)
    val days = t.toLocalDate().toEpochDay() - now.withZoneSameInstant(zone).toLocalDate().toEpochDay()
    val day = when (days) {
        0L -> "today"
        1L -> "tomorrow"
        -1L -> "yesterday"
        else -> if (t.year == now.year) Day.format(t) else DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.ENGLISH).format(t)
    }
    return "$day ${Clock.format(t)}"
}

/** Where a run works. */
@Immutable
sealed interface WorkIn {
    data object Project : WorkIn
    /** [fromOrigin]: T3's `startFromOrigin`, true for a new task; a task saved without it reads as false (scheduledTaskDraft.ts). */
    data class Worktree(val base: String, val fromOrigin: Boolean = true) : WorkIn
    data class Existing(val path: String) : WorkIn
}

enum class ThreadMode(val wire: String, val title: String, val about: String) {
    New("new_thread", "A new thread each time", "Every run starts its own"),
    Continue("continue", "One thread", "Runs go on with one conversation"),
    Fresh("fresh_session", "One thread, anew", "One thread; each run forgets the last"),
}

@Immutable
data class Task(
    val environmentId: String,
    val id: String,
    val title: String,
    val prompt: String,
    val on: Boolean,
    val schedule: Schedule,
    val projectId: String,
    val threadId: String?,
    val mode: ThreadMode,
    val work: WorkIn,
    val instanceId: String,
    val model: String,
    val nextRun: Instant?,
    val lastRun: Instant?,
    val lastStatus: String,
    val lastError: String,
    val runs: Int,
    val webhookUrl: String,
    val webhookPath: String,
    val blocked: String,
    val raw: JsonObject,
    val send: SendMode = SendMode.Queue,
    val gate: String = "",
) {
    fun line(zone: ZoneId): String = listOfNotNull(
        schedule.words(zone),
        if (blocked.isNotEmpty()) blocked else if (!on) "Paused" else nextRun?.let { "next ${whenWords(it, zone)}" },
    ).joinToString(" · ")

    companion object {
        fun of(environmentId: String, t: JsonElement): Task? {
            val s = Schedule.of(t["schedule"]) ?: return null
            val w = t["workspaceStrategy"]
            val threadId = t.text("threadId")
            return Task(
                environmentId, t.words("id"), t.words("title"), t.words("prompt"), t.flag("enabled"), s, t.words("projectId"), threadId,
                ThreadMode.entries.firstOrNull { it.wire == t.text("threadMode") } ?: if (threadId == null) ThreadMode.New else ThreadMode.Continue,
                when (w.text("type")) {
                    "worktree" -> WorkIn.Worktree(w.words("baseRef"), w.flag("startFromOrigin"))
                    "existing_worktree" -> WorkIn.Existing(w.words("worktreePath"))
                    else -> WorkIn.Project
                },
                t.at("modelSelection", "instanceId").asText.orEmpty(), t.at("modelSelection", "model").asText.orEmpty(), instant(t.text("nextRunAt")), instant(t.text("lastRunAt")),
                t.words("lastRunStatus"), t.words("lastRunError"), t.int("runCount"), t["webhook"].words("url"), t["webhook"].words("path"), t.words("blockedByPolicy"), t as JsonObject,
                SendMode.entries.firstOrNull { it.wire == t.text("sendMode") } ?: SendMode.Queue, t.words("gateScript"),
            )
        }

        private fun instant(s: String?): Instant? = s?.let { runCatching { Instant.parse(it) }.getOrNull() }
    }
}

@Immutable
data class TaskModel(val instanceId: String, val model: String, val name: String, val about: String)

@Immutable
data class TaskProject(val environmentId: String, val id: String, val name: String, val mark: dev.terncode.design.project.ProjectMark? = null)

@Immutable
data class Delivery(val id: String, val at: Instant?, val outcome: String, val method: String, val bytes: Int, val error: String)

/** The scheduled tasks of all machines. Main thread. */
@Stable
class Tasks(private val machines: () -> List<MachineCalls>, private val tell: (String) -> Unit, main: CoroutineContext = Dispatchers.Main.immediate) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val byMachine = mutableStateMapOf<String, List<Task>>()
    private val zones = mutableStateMapOf<String, ZoneId>()
    private val troubles = mutableStateMapOf<String, String>()
    val all: List<Task> get() = byMachine.values.flatten().sortedWith(compareBy({ !it.on }, { it.nextRun ?: Instant.MAX }, { it.title.lowercase() }))
    val isKnown: Boolean get() = byMachine.isNotEmpty() || troubles.size >= machines().size

    /** What this machine has is known. */
    fun knows(environmentId: String) = environmentId in byMachine
    val trouble: String get() = troubles.values.distinct().joinToString("\n")
    var saving by mutableStateOf(false)
        private set

    init {
        for (m in machines()) scope.launch {
            m.follow("scheduledTasks.subscribe").collect { t ->
                when (t) {
                    is Told.Value -> {
                        byMachine[m.environmentId] = t.value.list("tasks").mapNotNull { Task.of(m.environmentId, it) }
                        t.value.text("timeZone")?.let { z -> runCatching { ZoneId.of(z) }.getOrNull() }?.let { zones[m.environmentId] = it }
                        troubles.remove(m.environmentId)
                    }
                    is Told.Refused -> troubles[m.environmentId] = "${m.name}: ${t.words}"
                    Told.Lost -> if (m.environmentId !in byMachine) troubles[m.environmentId] = "${m.name} is not there"
                    else -> Unit
                }
            }
        }
    }

    fun machine(id: String): MachineCalls? = machines().firstOrNull { it.environmentId == id }

    val online: List<MachineCalls> get() = machines().filter { it.online.value }

    fun zone(id: String): ZoneId = zones[id] ?: ZoneId.systemDefault()

    fun find(environmentId: String, id: String): Task? = byMachine[environmentId]?.firstOrNull { it.id == id }

    fun setOn(t: Task, on: Boolean) = ask(t, "scheduledTasks.setEnabled", buildJsonObject {
        put("id", t.id)
        put("enabled", on)
    })

    fun runNow(t: Task) = ask(t, "scheduledTasks.runNow", id(t)) { tell("${t.title} runs") }

    fun rotate(t: Task) = ask(t, "scheduledTasks.rotateWebhookToken", id(t)) { tell("It has a new address") }

    fun delete(t: Task, then: () -> Unit) = ask(t, "scheduledTasks.delete", id(t), then)

    private fun id(t: Task) = buildJsonObject { put("id", t.id) }

    private fun ask(t: Task, method: String, payload: JsonObject, then: () -> Unit = {}) {
        val m = machine(t.environmentId) ?: return
        scope.launch { m.ask(method, payload).trouble(m.name)?.let(tell) ?: then() }
    }

    suspend fun deliveries(t: Task): List<Delivery> = machine(t.environmentId)?.ask("scheduledTasks.listWebhookDeliveries", buildJsonObject {
        put("id", t.id)
        put("acceptAnyOutcome", true)
    })?.value.list("deliveries").map { d -> Delivery(d.words("id"), runCatching { Instant.parse(d.words("receivedAt")) }.getOrNull(), d.words("outcome"), d.words("method"), d.int("bodyBytes"), d.words("error")) }

    suspend fun delivery(t: Task, id: String): JsonObject? = machine(t.environmentId)?.ask("scheduledTasks.getWebhookDelivery", buildJsonObject {
        put("id", t.id)
        put("deliveryId", id)
        put("acceptAnyOutcome", true)
    })?.value?.get("delivery") as? JsonObject

    fun save(d: TaskDraft, then: (Task?) -> Unit) {
        val m = machine(d.environmentId) ?: return tell("The machine is not there")
        if (saving) return
        saving = true
        scope.launch {
            val live = d.before?.let { find(d.environmentId, it.id) }
            val answer = m.ask("scheduledTasks.upsert", (live?.let(d::rebased) ?: d).encode(live?.schedule, m.config.value.at("environment", "capabilities").flag("scheduledTaskGateScripts")), 60_000)
            saving = false
            val json = (answer as? Answer.Given)?.value
            if (json == null) tell(answer.trouble(m.name).orEmpty()) else then(json["task"]?.let { Task.of(d.environmentId, it) })
        }
    }

    override fun close() = scope.cancel()
}
