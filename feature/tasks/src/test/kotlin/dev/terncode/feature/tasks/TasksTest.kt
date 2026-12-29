package dev.terncode.feature.tasks

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TasksTest {
    private val zone = ZoneId.of("UTC")
    private val now = ZonedDateTime.of(2026, 12, 1, 8, 0, 0, 0, zone)
    private fun of(json: String) = Schedule.of(Json.parseToJsonElement(json))!!

    @Test
    fun `schedules in words, and back as they came`() {
        val daily = of("""{"type":"fixed_time","timeOfDay":"9:30","weekdays":[1,2,3,4,5]}""")
        assertEquals("09:30 on weekdays", daily.words(zone, now))
        assertEquals("""{"type":"fixed_time","timeOfDay":"09:30","weekdays":[1,2,3,4,5]}""", daily.encode().toString())
        assertEquals("08:00 on Tue, Sun", of("""{"type":"fixed_time","timeOfDay":"08:00","weekdays":[0,2]}""").words(zone, now))
        assertEquals("Every 2 hours", of("""{"type":"interval","everyMs":7200000}""").words(zone, now))
        assertEquals("Every 90 minutes", of("""{"type":"interval","everyMs":5400000}""").words(zone, now))
        assertEquals("Once, tomorrow 07:15", of("""{"type":"once","runAt":"2026-12-02T09:15:00+02:00"}""").words(zone, now))
        val hook = """{"type":"webhook","signature":{"header":"x-sig","encoding":"hex","prefix":"sha256="},"maxDeliveryAgeMinutes":5,"dedupe":{"replayKey":"{{headers.id}}"},"filters":[{"path":"body.a","op":"in","value":["x","y"]},{"path":"headers.b","op":"exists"}]}"""
        assertEquals(hook, of(hook).encode().toString())
        assertNull(Schedule.of(Json.parseToJsonElement("""{"type":"lunar"}""")))
    }

    @Test
    fun `a task that is changed keeps what is not shown`() {
        val json = """{"id":"t1","title":"Check","prompt":"Look","enabled":true,"schedule":{"type":"interval","everyMs":60000},"projectId":"p","threadId":"th","workspaceStrategy":{"type":"worktree","baseRef":"main"},"modelSelection":{"instanceId":"claude","model":"m","options":[{"id":"effort","value":"high"}]},"runtimeMode":"auto","interactionMode":"default","nextRunAt":"2026-12-01T09:00:00Z","lastRunAt":null,"lastRunStatus":"never","lastRunError":null,"runCount":0}"""
        val t = Task.of("e", Json.parseToJsonElement(json))!!
        assertEquals(ThreadMode.Continue, t.mode)
        assertEquals(WorkIn.Worktree("main", fromOrigin = false), t.work)
        val same = TaskDraft.of(t).encode().toString()
        assertEquals(true, """"startFromOrigin":false""" in same)
        assertEquals(true, """"options":[{"id":"effort","value":"high"}]""" in same && """"runtimeMode":"auto"""" in same && """"threadId":"th"""" in same && """"requireExisting":true""" in same)
        val other = TaskDraft.of(t).copy(mode = ThreadMode.New, model = TaskModel("codex", "g", "G", "")).encode().toString()
        assertEquals(true, """"unbindThread":true""" in other && """"model":"g"}""" in other && "effort" !in other)
    }

    @Test
    fun `what is missing`() {
        val d = TaskDraft("e", title = "A", prompt = "B", projectId = "p", work = WorkIn.Project, model = TaskModel("i", "m", "M", ""))
        assertNull(d.missing)
        assertEquals("Choose a model", d.copy(model = null).missing)
        assertEquals("That time has passed", d.copy(schedule = Schedule.Once(Instant.EPOCH)).missing)
        assertEquals("A filter begins with body, headers or query", d.copy(schedule = Schedule.Webhook(listOf(Filter("x", "equals", "")))).missing)
    }

    @Test
    fun `a webhook sends only what was changed, and all of it when the machine has none to keep`() {
        fun task(schedule: String) = Task.of("e", Json.parseToJsonElement("""{"id":"t","title":"A","prompt":"B","enabled":true,"projectId":"p","workspaceStrategy":{"type":"root"},"schedule":$schedule}"""))!!
        val hook = task("""{"type":"webhook","filters":[{"path":"body.a","op":"exists"}],"dedupe":{"replayKey":"k"}}""")
        val sent = { d: TaskDraft, live: Schedule? -> (d.encode(live)["schedule"] as kotlinx.serialization.json.JsonObject).keys }
        val same = TaskDraft.of(hook)
        assertEquals(setOf("type", "maxDeliveryAgeMinutes"), sent(same, hook.schedule))
        assertEquals(setOf("type", "maxDeliveryAgeMinutes", "filters"), sent(same.copy(schedule = (hook.schedule as Schedule.Webhook).copy(filters = emptyList())), hook.schedule))
        assertEquals(setOf("type", "maxDeliveryAgeMinutes", "dedupe", "filters"), sent(same, Schedule.Every()))
    }

    @Test
    fun `back in its project a task has its thread and folder again`() {
        val t = Task.of("e", Json.parseToJsonElement("""{"id":"t","title":"A","prompt":"B","enabled":true,"projectId":"p","threadId":"th","threadMode":"continue","workspaceStrategy":{"type":"root"},"schedule":{"type":"interval","everyMs":60000},"sendMode":"auto","gateScript":"true"}"""))!!
        val away = TaskDraft.of(t).inProject("q")
        assertNull(away.threadId)
        assertEquals(WorkIn.Worktree(""), away.work)
        assertEquals(TaskDraft.of(t), away.inProject("p"))
        assertEquals(false, "sendMode" in away.encode() || "gateScript" in away.encode())
        assertEquals("null", away.copy(gate = " ").encode(gates = true)["gateScript"].toString())
    }

    @Test
    fun `what was changed elsewhere stays, unless it was changed here too`() {
        fun task(title: String, prompt: String, thread: String, every: Int) = Task.of("e", Json.parseToJsonElement("""{"id":"t","title":"$title","prompt":"$prompt","enabled":true,"projectId":"p","threadId":"$thread","threadMode":"continue","workspaceStrategy":{"type":"root"},"schedule":{"type":"interval","everyMs":$every}}"""))!!
        val d = TaskDraft.of(task("A", "B", "th", 60000)).copy(title = "Mine").rebased(task("Theirs", "New", "other", 120000))
        assertEquals(listOf("Mine", "New", "other", Schedule.Every(2)), listOf(d.title, d.prompt, d.threadId, d.schedule))
    }

    @Test
    fun `the next full hour is ahead, also when the clock goes back`() {
        assertEquals(Instant.parse("2026-12-01T09:00:00Z"), nextHour(Instant.parse("2026-12-01T08:00:00Z"), zone))
        assertEquals(Instant.parse("2026-10-25T01:00:00Z"), nextHour(Instant.parse("2026-10-25T00:30:00Z"), ZoneId.of("Europe/Berlin")))
    }

    /** T3 keeps the edge spaces of a task folder's path (#47733). */
    @Test
    fun `an existing folder whose name ends in a space`() {
        val d = TaskDraft("e", title = "A", prompt = "B", projectId = "p", work = WorkIn.Existing("/srv/quill "), model = TaskModel("i", "m", "M", ""))
        assertEquals(true, """"worktreePath":"/srv/quill """" in d.encode().toString())
        assertEquals("It needs the folder's path", d.copy(work = WorkIn.Existing("  ")).missing)
    }
}
