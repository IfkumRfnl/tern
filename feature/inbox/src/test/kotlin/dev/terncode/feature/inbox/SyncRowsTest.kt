package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.LinkPhase
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.sync.EnvironmentRows
import dev.terncode.feature.inbox.sync.RequestText
import dev.terncode.feature.inbox.sync.RowEdit
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.feature.inbox.sync.StoredRow
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.Cancellable
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.OlderCursor
import dev.terncode.sync.ShellLoad
import dev.terncode.sync.ShellRequest
import dev.terncode.sync.ShellSubscription
import dev.terncode.sync.StreamSink
import dev.terncode.sync.SyncClock
import dev.terncode.sync.SyncHttp
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.SyncProblems
import dev.terncode.sync.SyncStore
import dev.terncode.sync.SyncTransport
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.ThreadSubscription
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.shell.ShellSession
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadInput
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The rows of the inbox from a real shell session: over T3's golden shell streams, and over rows written for a rule. */
class SyncRowsTest {
    private class Shell(listener: (ShellState, ShellChange) -> Unit) {
        private var sink: StreamSink<ShellInput>? = null
        var problem: Throwable? = null
        private val transport = object : SyncTransport {
            override fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>) = Cancellable { }
            override fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>): Cancellable {
                this@Shell.sink = sink
                return Cancellable { }
            }

            override fun turnItem(threadId: String, itemId: String, done: (TurnItem?) -> Unit) = done(null)
        }
        private val http = object : SyncHttp {
            override fun thread(threadId: String, done: (ThreadLoad) -> Unit) = done(ThreadLoad.Unavailable)
            override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) = done(HistoryLoad.Failed("none"))
            override fun shell(request: ShellRequest, done: (ShellLoad) -> Unit): Cancellable {
                done(ShellLoad.Failed)
                return Cancellable { }
            }
        }
        private val store = object : SyncStore {
            override fun loadThread(threadId: String, done: (CachedThread?) -> Unit) = done(null)
            override fun saveThread(thread: CachedThread, change: ThreadChange) = Unit
            override fun removeThread(threadId: String) = Unit
            override fun loadShell(done: (CachedShell?) -> Unit) = done(null)
            override fun saveShell(shell: CachedShell, change: ShellChange) = Unit
        }
        private val clock = object : SyncClock {
            override fun nowMillis() = 0L
            override fun after(delayMillis: Long, task: () -> Unit) = Cancellable { }
        }
        val session = ShellSession(SyncPorts(transport, http, store, clock, SyncProblems { _, e -> problem = problem ?: e })) { state, change -> listener(state, change) }

        init {
            session.open()
            session.connected(null)
        }

        fun send(vararg values: String) {
            checkNotNull(sink) { "not subscribed" }.received(values.map(ShellInput::decode))
            problem?.let { throw it }
        }
    }

    private val now = ShellRows.millis("2026-06-21T00:00:00.000Z")

    private fun rows() = EnvironmentRows("env", { null }, { now })

    private fun Collection<InboxRow>.byKey() = associateBy { it.key.threadId }

    private fun settled(id: String, at: String) =
        """{"id":"$id","projectId":"p","title":"$id","status":"completed","createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"$at","settledOverride":"settled","settledAt":"$at"}"""

    private fun snapshot(sequence: Int, count: Int, vararg threads: String) =
        """{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":$sequence,"threads":[${threads.joinToString(",")}],"projects":[{"id":"p","title":"reef","workspaceRoot":"/x/reef"}],"olderSettled":{"before":"2026-06-01T00:00:00.000Z","asOfSequence":$sequence,"counts":[{"projectId":"p","count":$count}]}}}"""

    /** T3 `resolveThreadConnectionStatus` and `remoteWorking` (threadShell.ts at 2fe9f932): over rows of the store, then of the shell. */
    @Test
    fun `work in hand says how its machine is reached, and a delegated task working elsewhere makes its parent work`() {
        val rows = rows()
        val working = InboxRow(
            ThreadKey("env", "w"), dev.terncode.feature.inbox.model.RowProject("env", "p", "reef", "R", 0),
            "w", dev.terncode.feature.inbox.model.RowPlace(Bucket.Working, 1), dev.terncode.feature.inbox.model.RowTime(1),
            dev.terncode.feature.inbox.model.RowLine(LineKind.Plain, ""), dev.terncode.feature.inbox.model.RowMarks(dev.terncode.feature.inbox.model.ProviderMark.Codex),
            status = dev.terncode.feature.inbox.model.RowStatus(dev.terncode.feature.inbox.model.RowStatusKind.Working, 1),
        )
        rows.start(listOf(working))
        rows.link(LinkPhase.Connecting)
        assertEquals(dev.terncode.feature.inbox.model.RowStatusKind.Connecting, rows.row("w")?.status?.kind)
        rows.link(LinkPhase.Connected)
        assertSame(working, rows.row("w"), "the stored row again")
        val shell = Shell { state, change -> rows.shell(state, change) }
        val run = """{"id":"r","projectId":"p","title":"r","status":"running","latestRunId":"x","activeRunId":"x","createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-01T00:00:00.000Z"}"""
        val parent = """{"id":"parent","projectId":"p","title":"parent","status":"completed","latestRunId":"y","createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-01T00:00:00.000Z"}"""
        val task = """{"id":"task","projectId":"p","title":"task","status":"running","latestRunId":"z","activeRunId":"z","delegatedFrom":{"environmentId":"other","threadId":"p1"},"createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-01T00:00:00.000Z"}"""
        shell.send(snapshot(1, 0, run, parent, task))
        rows.link(LinkPhase.Offline)
        assertEquals(dev.terncode.feature.inbox.model.RowStatusKind.Offline, rows.row("r")?.status?.kind)
        assertNull(rows.row("parent")?.status, "what ended stays as it ended")
        assertEquals(listOf(ThreadKey("other", "p1")), rows.delegatedAtWork())
        rows.link(LinkPhase.Connected)
        rows.remoteWork(setOf("parent"))
        assertEquals(Bucket.Working, rows.row("parent")?.bucket)
        assertEquals(dev.terncode.feature.inbox.model.RowStatusKind.Working, rows.row("parent")?.status?.kind)
        rows.remoteWork(emptySet())
        assertEquals(Bucket.Recent, rows.row("parent")?.bucket)
    }

    /** T3 counts all that are older than its cut, also those it has sent. Pages go on where the last one ended, and go with a new snapshot. */
    @Test
    fun `older settled threads come in pages`() {
        val rows = rows()
        val shell = Shell { state, change -> rows.shell(state, change) }
        shell.send(snapshot(1, 4, settled("new", "2026-06-10T00:00:00.000Z"), settled("sent", "2026-05-30T00:00:00.000Z")))
        assertEquals(3, rows.older, "one of the four is here")
        assertEquals(OlderCursor("2026-06-01T00:00:00.000Z", null), rows.frontier)
        fun page(vararg t: String) = DirectDecoder.shellPage("""{"snapshotSequence":1,"threads":[${t.joinToString(",")}],"counts":[]}""")
        rows.olderPage(page(settled("sent", "2026-05-30T00:00:00.000Z"), settled("b", "2026-05-29T00:00:00.000Z")), 2)
        assertEquals(setOf("new", "sent", "b"), rows.all.map { it.key.threadId }.toSet())
        assertEquals(2, rows.older)
        assertEquals(OlderCursor("2026-05-29T00:00:00.000Z", "b"), rows.frontier)
        rows.olderPage(page(settled("c", "2026-05-28T00:00:00.000Z")), 2)
        assertNull(rows.frontier, "a short page is the last")
        shell.send(snapshot(9, 4, settled("new", "2026-06-10T00:00:00.000Z")))
        assertEquals(setOf("new"), rows.all.map { it.key.threadId }.toSet())
        assertEquals(4, rows.older)
        assertEquals(OlderCursor("2026-06-01T00:00:00.000Z", null), rows.frontier)
    }

    @Test
    fun `rows kept up with the changes are those made anew, over every golden shell`() {
        var told = 0
        for (file in File(System.getProperty("tern.fixtures"), "core/shell").listFiles()!!.sorted()) {
            val kept = rows()
            var latest: ShellState? = null
            val shell = Shell { state, change ->
                val before = kept.all.toList().byKey()
                kept.shell(state, change)
                latest = state
                if (state.data != null) {
                    val anew = rows().also { it.shell(state, ShellChange.EMPTY) }
                    assertEquals(anew.all.toList().byKey(), kept.all.toList().byKey(), file.name)
                    assertEquals(anew.projects.toSet(), kept.projects.toSet(), file.name)
                    for (row in kept.all) before[row.key.threadId]?.let { if (it == row) assertSame(it, row, "an equal row keeps its object") }
                    told++
                }
            }
            for (line in file.readLines()) if (line.startsWith("V ")) shell.send(line.drop(2))
            val data = latest?.data ?: continue
            assertEquals(data.threads.filter { ShellRows.isListed(it) }.map { it.id }.toSet(), kept.all.map { it.key.threadId }.toSet(), file.name)
            for (row in kept.all) {
                val stored = StoredRow.decode("env", row.key.threadId, row.title, row.bucket.ordinal.toLong(), row.place.unread, StoredRow.encode(row), now)
                assertNotNull(stored, row.toString())
                assertEquals(row.place.copy(memo = null), stored!!.place, "the cache keeps no undo memo")
                assertEquals(row.time, stored.time)
                assertEquals(row.status, stored.status)
                assertEquals(row.request?.id, stored.request?.id)
                assertNull(stored.request?.command, "a command that nobody has asked for again cannot be allowed")
            }
        }
        println("shell states told: $told")
        assertTrue(told > 100, "$told")
    }

    private fun thread(id: String, more: String = "") =
        """{"id":"$id","projectId":"p","title":"T $id","providerInstanceId":"claudeAgent","status":"completed","latestRunId":"r1","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"${if (more.isEmpty()) "" else ",$more"}}"""

    private fun snapshot(vararg threads: String) =
        """{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":1,"threads":[${threads.joinToString(",")}],"projects":[{"id":"p","title":"reef","workspaceRoot":"/x/reef"}]}}"""

    private fun of(vararg threads: String): EnvironmentRows = rows().also { r -> Shell { s, c -> r.shell(s, c) }.send(snapshot(*threads)) }

    private fun one(more: String): InboxRow? = of(thread("t", more)).all.singleOrNull()

    @Test
    fun `the pull request of the branch stands in for a link, unless it was taken off`() {
        val branch = """"branchPullRequest":{"projectId":"p","repository":"tern/app","number":7,"url":"https://github.com/tern/app/pull/7"}"""
        fun link(n: Int, source: String) = """{"host":"github.com","repository":"tern/app","number":$n,"url":"https://github.com/tern/app/pull/$n","source":"$source","linkedAt":"2026-06-20T00:00:00.000Z","snapshot":null,"stack":null}"""
        assertEquals(7, one(branch)!!.marks.pull?.number)
        assertEquals(listOf("github.com/tern/app#7"), one(branch)!!.marks.pulls)
        assertEquals(null, one("""$branch,"pullRequests":[${link(7, "stack-dismissed")}]""")!!.marks.pull)
        val both = one("""$branch,"pullRequests":[${link(8, "manual")},${link(9, "stack-dismissed")},${link(6, "stack")}]""")!!.marks
        assertEquals(listOf("github.com/tern/app#8", "github.com/tern/app#6"), both.pulls)
    }

    @Test
    fun `where a thread stands`() {
        fun bucket(more: String) = one(more)?.bucket
        val asks = """"pendingRuntimeRequest":{"id":"q","kind":"command","createdAt":"2026-06-20T00:00:00.000Z"}"""
        assertEquals(Bucket.Recent, bucket(""))
        assertEquals(Bucket.NeedsYou, bucket(asks))
        assertEquals(Bucket.NeedsYou, bucket(asks.replace("command", "user_input")))
        // T3 does not ask the user about these.
        assertEquals(Bucket.Recent, bucket(asks.replace("command", "auth_refresh")))
        assertEquals(Bucket.Working, bucket(""""activityRunStatus":"running""""))
        assertEquals(Bucket.Working, bucket(""""pendingBackgroundTasks":[{"kind":"subagent"}]"""))
        assertEquals(Bucket.Recent, bucket(""""pendingBackgroundTasks":[{"kind":"command"}]"""))
        assertEquals(Bucket.Working, bucket(""""pendingBackgroundTasks":[{"kind":"command","awaited":true}]"""))
        assertEquals(Bucket.Settled, bucket(""""settledOverride":"settled","settledAt":"2026-06-20T00:00:00.000Z""""))
        assertEquals(Bucket.Recent, bucket(""""settledOverride":"active""""))
        assertEquals(Bucket.Snoozed, bucket(""""snoozedUntil":"2026-06-22T00:00:00.000Z","snoozedAt":"2026-06-20T00:00:00.000Z""""))
        assertEquals(Bucket.Recent, bucket(""""snoozedUntil":"2026-06-20T12:00:00.000Z""""))
        assertEquals(Bucket.NeedsYou, bucket(""""snoozedUntil":"2026-06-22T00:00:00.000Z",$asks"""), "an approval ends a snooze")
        assertNull(bucket(""""archivedAt":"2026-06-20T00:00:00.000Z""""))
        assertNull(bucket(""""deletedAt":"2026-06-20T00:00:00.000Z""""))
        assertNull(bucket(""""lineage":{"parentThreadId":"x","relationshipToParent":"subagent"}"""))
        assertNull(bucket(""""lineage":{"parentThreadId":"x","relationshipToParent":"fork","sideChat":true}"""))
        assertEquals(Bucket.Recent, bucket(""""lineage":{"parentThreadId":"x","relationshipToParent":"fork"}"""))
    }

    @Test
    fun `a thread that moved is known by where it goes on`() {
        val rows = of(
            thread("gone", """"handoff":{"state":"departed","handoffId":"h","environmentId":"other","label":"Other","threadId":"thread:import:1"}"""),
            thread("going", """"handoff":{"state":"departing","handoffId":"h","environmentId":"other","label":"Other"}"""), thread("here"),
            thread("came", """"movedFrom":{"environmentId":"old","threadId":"was"}"""),
        )
        assertEquals(mapOf("gone" to ThreadKey("other", "thread:import:1")), rows.moved)
        assertEquals(mapOf("came" to ThreadKey("old", "was")), rows.cameFrom)
        assertEquals(4, rows.all.size, "whether it is listed depends on whether the other one is")
    }

    @Test
    fun `a failure is there until it was seen`() {
        val fresh = of(thread("t", """"lastError":"It broke\nbadly","latestRunCompletedAt":"2026-06-20T10:00:00.000Z","lastVisitedAt":"2026-06-20T09:00:00.000Z"""").replace("completed\",\"latestRunId", "failed\",\"latestRunId")).all.single()
        assertEquals(Bucket.NeedsYou, fresh.bucket)
        assertEquals(LineKind.Failed, fresh.line.kind)
        assertEquals("It broke", fresh.line.text)
        val seen = of(thread("t", """"latestRunCompletedAt":"2026-06-20T10:00:00.000Z","lastVisitedAt":"2026-06-20T11:00:00.000Z"""").replace("completed\",\"latestRunId", "failed\",\"latestRunId")).all.single()
        assertEquals(Bucket.Recent, seen.bucket)
    }

    @Test
    fun `unread is a run that ended after the last visit`() {
        fun unread(more: String) = one(more)!!.place.unread
        assertTrue(unread(""""latestRunCompletedAt":"2026-06-20T10:00:00.000Z","lastVisitedAt":"2026-06-20T09:00:00.000Z""""))
        assertTrue(!unread(""""latestRunCompletedAt":"2026-06-20T10:00:00.000Z","lastVisitedAt":"2026-06-20T10:00:00.000Z""""))
        assertTrue(!unread(""""latestRunCompletedAt":"2026-06-20T10:00:00.000Z""""), "never visited says nothing")
    }

    @Test
    fun `the text of a request belongs to that request`() {
        val asks = { id: String -> """"pendingRuntimeRequest":{"id":"$id","kind":"command","createdAt":"2026-06-20T00:00:00.000Z"}""" }
        val r = rows()
        val shell = Shell { s, c -> r.shell(s, c) }
        shell.send(snapshot(thread("t", asks("q1"))))
        assertNull(r.all.single().request!!.command)
        assertEquals("Wants to run a command", r.all.single().line.text)
        assertEquals(listOf(EnvironmentRows.Wanted("t", "q1")), r.wanted(8))
        r.text("t", RequestText("q1", RequestKind.Command, "ls -la"))
        assertEquals("ls -la", r.all.single().request!!.command)
        assertEquals(LineKind.Code, r.all.single().line.kind)
        assertEquals(emptyList<Any>(), r.wanted(8))
        // Another request came: the old text is not shown for it, not even for a moment.
        shell.send("""{"kind":"thread.updated","sequence":2,"location":"active","thread":${thread("t", asks("q2"))}}""")
        assertNull(r.all.single().request!!.command)
        assertEquals("q2", r.all.single().request!!.id)
        r.text("t", RequestText("q1", RequestKind.Command, "ls -la"))
        assertNull(r.all.single().request!!.command, "a late text of the old request")
        r.text("t", RequestText("q2", RequestKind.Question, "rm -rf /"))
        assertNull(r.all.single().request!!.command, "of another kind")
    }

    @Test
    fun `only a command can be allowed from a row`() {
        for ((kind, of) in listOf("permission" to RequestKind.Other, "user_input" to RequestKind.Question, "file-change" to RequestKind.Files)) {
            val r = of(thread("t", """"pendingRuntimeRequest":{"id":"q","kind":"$kind","createdAt":"2026-06-20T00:00:00.000Z"}"""))
            r.text("t", RequestText("q", of, "rm -rf /"))
            assertEquals(of, r.all.single().request!!.kind)
            assertNull(r.all.single().request!!.command, kind)
        }
    }

    @Test
    fun `a project that changes its name changes it on its rows`() {
        val r = rows()
        val shell = Shell { s, c -> r.shell(s, c) }
        shell.send(snapshot(thread("t")))
        shell.send("""{"kind":"project.updated","sequence":2,"project":{"id":"p","title":"lagoon","workspaceRoot":"/x/reef"}}""")
        assertEquals("lagoon", r.all.single().project.name)
        assertEquals("lagoon", r.projects.single().name)
    }

    @Test
    fun `no more than asked for, the newest first`() {
        val r = of(*Array(12) { thread("t$it", """"pendingRuntimeRequest":{"id":"q$it","kind":"command","createdAt":"2026-06-20T00:${10 + it}:00.000Z"}""") })
        assertEquals((11 downTo 4).map { "t$it" }, r.wanted(8).map { it.threadId })
    }

    @Test
    fun `a subagent that asks brings its parent up, and lets it go`() {
        val child = { asks: String -> thread("c", """"lineage":{"parentThreadId":"t","relationshipToParent":"subagent"}$asks""") }
        val r = rows()
        val shell = Shell { s, c -> r.shell(s, c) }
        shell.send(snapshot(thread("t"), child("")))
        assertEquals(Bucket.Recent, r.all.single().bucket)
        shell.send("""{"kind":"thread.updated","sequence":2,"location":"active","thread":${child(""","pendingRuntimeRequest":{"id":"q","kind":"command"}""")}}""")
        assertEquals(Bucket.NeedsYou, r.all.single().bucket)
        assertNull(r.all.single().request, "it is answered in the subagent's own thread")
        shell.send("""{"kind":"thread.updated","sequence":3,"location":"active","thread":${child("")}}""")
        assertEquals(Bucket.Recent, r.all.single().bucket)
    }

    @Test
    fun `a background wait only the user can end asks for input, not work`() {
        val waits = """"pendingBackgroundTasks":[{"taskId":"b","kind":"command","awaited":true,"needsUserAction":true,"needsUserActionAt":"2026-06-20T12:00:00.000Z"}]"""
        val row = one(waits)!!
        assertEquals(Bucket.NeedsYou, row.bucket)
        assertEquals(dev.terncode.feature.inbox.model.RowStatusKind.NeedsYou, row.status?.kind)
        // Snoozed after the wait was marked: "ask me later"; snoozed before it: it wakes.
        val snooze = { at: String -> """"snoozedUntil":"2026-06-22T00:00:00.000Z","snoozedAt":"$at",$waits""" }
        assertEquals(Bucket.Snoozed, one(snooze("2026-06-20T13:00:00.000Z"))!!.bucket)
        assertEquals(Bucket.NeedsYou, one(snooze("2026-06-20T11:00:00.000Z"))!!.bucket)
        // A subagent's such wait rolls up to its parent though its run is over.
        val child = thread("c", """"lineage":{"parentThreadId":"t","relationshipToParent":"subagent"},$waits""")
        assertEquals(Bucket.NeedsYou, of(thread("t"), child).all.single().bucket)
    }

    @Test
    fun `what the user does is shown at once and can be taken back`() {
        val r = of(thread("t"))
        r.edit("t", RowEdit.Settled)
        assertEquals(Bucket.Settled, r.all.single().bucket)
        r.edit("t", RowEdit.Snoozed(now + 1000))
        assertEquals(Bucket.Snoozed, r.all.single().bucket)
        assertEquals(now + 1000, r.nextWake())
        r.edit("t", RowEdit.Pinned(true))
        assertTrue(r.all.single().place.pinned)
        r.edit("t", RowEdit.Gone)
        assertEquals(emptyList<InboxRow>(), r.all.toList())
        r.edit("t", null)
        assertEquals(Bucket.Recent, r.all.single().bucket)
        assertTrue(!r.all.single().place.pinned)
    }

    @Test
    fun `a message that did not get through is said on its row`() {
        val r = of(thread("t"), thread("u"))
        r.troubles(mapOf("t" to "Refused. Open to see"))
        assertEquals(LineKind.Failed to "Refused. Open to see", r.all.byKey().getValue("t").line.let { it.kind to it.text })
        assertEquals(LineKind.Plain, r.all.byKey().getValue("u").line.kind)
        r.troubles(emptyMap())
        assertEquals(LineKind.Plain, r.all.byKey().getValue("t").line.kind)
    }

    @Test
    fun `the first frame stands until the machine's own rows are there`() {
        val stored = one("")!!
        val r = rows()
        r.start(listOf(stored))
        assertSame(stored, r.all.single())
        Shell { s, c -> r.shell(s, c) }.send(snapshot(thread("t")))
        assertSame(stored, r.all.single(), "the same content keeps the object of the first frame")
    }

    @Test
    fun `a cached snooze expires while the machine is offline and stays awake on reconnect`() {
        val cached = one(""""snoozedUntil":"2026-06-22T00:00:00.000Z"""")!!
        val until = cached.time.snoozedUntil
        var clock = until - 1
        val r = EnvironmentRows("env", { null }, { clock })
        r.start(listOf(cached))
        r.link(LinkPhase.Offline)
        assertEquals(until, r.wake())
        assertEquals(Bucket.Snoozed, r.all.single().bucket)

        clock = until
        assertEquals(0L, r.wake())
        assertEquals(Bucket.Recent, r.all.single().bucket)
        r.link(LinkPhase.Connecting)
        assertEquals(Bucket.Recent, r.all.single().bucket)
        assertEquals(0L, r.all.single().time.snoozedUntil)
    }

    @Test
    fun `a stored row that cannot be read is left out, and one whose snooze is over is awake`() {
        val row = one(""""snoozedUntil":"2026-06-22T00:00:00.000Z","title":"x"""")!!
        val line = StoredRow.encode(row)
        fun decode(bucket: Long, text: String, at: Long) = StoredRow.decode("env", "t", "x", bucket, false, text, at)
        assertEquals(Bucket.Snoozed, decode(3, line, now)!!.bucket)
        val awake = decode(3, line, now + 10 * 86_400_000L)!!
        assertEquals(Bucket.Recent, awake.bucket)
        assertEquals(0L, awake.time.snoozedUntil)
        assertNull(decode(StoredRow.UNLISTED, line, now))
        for (cut in 0 until line.length) decode(3, line.take(cut), now)
        assertNull(decode(3, line.take(line.length / 2), now))
        assertNull(decode(3, "0" + line.drop(1), now))
        assertNull(decode(3, "", now))
        assertEquals(ThreadKey("env", "t"), decode(3, line, now)!!.key)
    }
}
