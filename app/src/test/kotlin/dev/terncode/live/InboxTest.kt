package dev.terncode.live

import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.MachineLink
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.view.ViewPhase
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.thread.ThreadState
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The inbox over a machine that the test plays, and what the first frame has. */
class InboxTest {
    @TempDir
    lateinit var directory: Path
    private val rigs = ArrayList<Rig>()

    private fun rig() = Rig(directory.toFile()).also { rigs += it }

    @AfterEach
    fun close() = rigs.forEach { runCatching { it.close() } }

    private fun types(rig: Rig) = rig.played.sent.map { (ServerCatalog.parse(it.command.payload)["type"] as JsonPrimitive).contentOrNull }

    private fun key(id: String) = ThreadKey("env", id)

    // The first frame

    @Test
    fun `two machines can use the same project id in the live and cached inbox`() {
        val names = Rig(directory.toFile(), keepsRows = true).live(PlayedMachine.row("one")).use { rig ->
            val first = rig.played
            val machine = rig.machine
            rig.bring("other", start = false)
            rig.until("second machine") { rig.machine.isOnline && rig.played.shellSink != null }
            rig.played.shell(PlayedMachine.snapshot(PlayedMachine.row("two")).replace("reef", "dune"), PlayedMachine.SYNCED)
            rig.until("both projects") { rig.backend.projectList.value.size == 2 && rig.row("two") != null }

            // Write a row for the first machine after the second supplied its version of project p.
            first.shell("""{"kind":"thread.updated","sequence":2,"location":"active","thread":${PlayedMachine.row("late")}}""")
            rig.until("new row") { rig.row("late") != null }
            machine.post { machine.background() }
            rig.onSync { rig.machine.background() }
            listOf(rig.backend.projectName("env", "p"), rig.backend.projectName("other", "p"))
        }
        val restarted = rig()
        restarted.backend.load()
        assertEquals("reef", restarted.row("late")?.project?.name)
        assertEquals("dune", restarted.row("two")?.project?.name)
        assertEquals(listOf("reef", "dune"), names)
    }

    @Test
    fun `a thread that moved twice stands once, also when the machine between is not known here`() {
        val rig = rig().live(PlayedMachine.row("first", """"handoff":{"state":"departed","handoffId":"h","environmentId":"between","label":"Between","threadId":"second"}"""), PlayedMachine.row("stays"))
        assertTrue(rig.row("first") != null, "where it went on is not listed")
        rig.bring("other", start = false)
        rig.until("second machine") { rig.machine.isOnline && rig.played.shellSink != null }
        rig.played.shell(PlayedMachine.snapshot(PlayedMachine.row("third", """"movedFrom":{"environmentId":"between","threadId":"second"}""")), PlayedMachine.SYNCED)
        rig.until("one row") { rig.row("third") != null && rig.row("first") == null }
        assertTrue(rig.row("stays") != null)
    }

    @Test
    fun `a project rename reaches the first frame even if its threads did not change`() {
        Rig(directory.toFile(), keepsRows = true).live(PlayedMachine.row("one")).use { first ->
            first.onSync { first.machine.background() }
        }
        Rig(directory.toFile(), keepsRows = true).use { second ->
            second.backend.load()
            assertEquals("reef", second.row("one")?.project?.name)
            second.bring()
            second.until("subscribed") { second.played.shellSink != null && second.backend.projectName("env", "p") == "reef" }
            second.played.shell(PlayedMachine.SYNCED, """{"kind":"project.updated","sequence":2,"project":{"id":"p","title":"dune","workspaceRoot":"/x/reef"}}""")
            second.until("renamed") { second.row("one")?.project?.name == "dune" }
        }
        val restarted = rig()
        restarted.backend.load()
        assertEquals("dune", restarted.row("one")?.project?.name)
    }

    @Test
    fun `a project removed on the machine no longer supplies a name or workspace path`() {
        val rig = rig().live()
        val backend = rig.backend
        assertEquals("reef", backend.projectName("env", "p"))
        assertEquals("/x/reef", backend.projectPath("env", "p"))
        rig.played.shell("""{"kind":"project.removed","sequence":2,"projectId":"p"}""")
        rig.until("removed") { backend.projectList.value.isEmpty() }
        assertEquals("", backend.projectName("env", "p"))
        assertEquals("", backend.projectPath("env", "p"))
    }

    @Test
    fun `the first frame has the rows of the cache, and needs neither network nor keys nor the user file`() {
        val first = Rig(directory.toFile(), keepsRows = true).also { rigs += it }.live(PlayedMachine.row("t1"), PlayedMachine.row("ask", PlayedMachine.asks("q1")))
        first.onSync { first.machine.background() }
        first.close()
        rigs.clear()

        val second = rig()
        val from = System.nanoTime()
        second.backend.load()
        println("TC_EVIDENCE load of the first frame on the PC, new files open: ${(System.nanoTime() - from) / 1_000} us")
        assertEquals(listOf("cache"), second.touched.distinct(), "only the cache was opened")
        val state = second.backend.inbox.state.value
        assertEquals(listOf("ask", "t1"), second.rows().map { it.key.threadId })
        assertEquals("Sandbox", state.environments.single().name)
        val asked = second.row("ask")!!
        assertEquals(Bucket.NeedsYou to "reef", asked.bucket to asked.project.name)
        assertNull(asked.request!!.command, "Review, never Allow, until the machine was asked")
    }

    @Test
    fun `the state is there when load returns, and an empty phone is empty`() {
        val rig = rig()
        rig.backend.load()
        assertEquals(emptyList<String>(), rig.touched.toList(), "a phone that knows no machine opens nothing")
        assertEquals(emptyList<Any>(), rig.backend.inbox.state.value.sections)
    }

    // Live

    @Test
    fun `machines and rows`() {
        val rig = rig().live(PlayedMachine.row("t1"))
        val e = rig.backend.inbox.state.value.environments.single()
        assertEquals(LinkStatus.Online to "Loopback", e.link.status to e.link.route)
        rig.until("caught up") { rig.backend.inbox.state.value.environments.single().link.live }
        rig.played.shell("""{"kind":"thread.updated","sequence":2,"location":"active","thread":${PlayedMachine.row("t2")}}""")
        rig.until("a row") { rig.row("t2") != null }
        rig.played.lose(comesBack = false)
        rig.until("connecting") { rig.backend.inbox.state.value.environments.single().link.status == LinkStatus.Connecting }
        assertEquals(2, rig.rows().size, "the rows stay")
        rig.backend.inbox.dispatch(InboxAction.ShowEnvironment("env", false))
        rig.until("hidden") { rig.rows().isEmpty() }
    }

    @Test
    fun `a machine that cannot be reached says so and can be switched off, and comes back with its threads`() {
        val rig = Rig(directory.toFile(), keepsRows = true).also { rigs += it }.live(PlayedMachine.row("t"))
        fun env() = rig.backend.inbox.state.value.environments.single()
        rig.played.lose(comesBack = false)
        rig.until("the reason: ${env().link}") { env().link == MachineLink(LinkStatus.Connecting, problem = "Not reachable, trying again") }
        rig.backend.inbox.dispatch(InboxAction.SwitchEnvironment("env", false))
        rig.until("off") { !env().isOn && rig.rows().isEmpty() && rig.machine.status.state == dev.terncode.sync.SessionState.Idle }
        assertTrue(env().shown, "what the user chose for the list stays")
        rig.played.isThere = true
        rig.settle()
        assertFalse(rig.machine.isOnline, "it is left alone")
        rig.backend.inbox.dispatch(InboxAction.SwitchEnvironment("env", true))
        rig.until("on") { env().isOn && env().link.online && rig.rows().size == 1 }
    }

    @Test
    fun `texts of requests come one after the other, and the threads are left again`() {
        val rig = rig().live(*Array(3) { PlayedMachine.row("a$it", PlayedMachine.asks("q$it")) }, PlayedMachine.row("idle"))
        repeat(4) { n ->
            rig.until("thread $n is looked at") { rig.played.threads.isNotEmpty() }
            val id = rig.played.threads.keys.single()
            // A row that comes meanwhile, and stands above, waits its turn.
            if (n == 0) {
                rig.played.shell("""{"kind":"thread.updated","sequence":2,"location":"active","thread":${PlayedMachine.row("late", """"pendingRuntimeRequest":{"id":"qlate","kind":"command","createdAt":"2026-06-21T00:00:00.000Z"}""")}}""")
                rig.until("the late row") { rig.row("late") != null }
                Thread.sleep(400)
                rig.settle()
            }
            assertEquals(1, rig.played.threads.size, "one at a time")
            rig.played.thread(id, PlayedMachine.window(id, request = if (id == "late") "qlate" else "q" + id.drop(1), prompt = "run $id"), PlayedMachine.SYNCED)
            rig.until("its text") { rig.row(id)!!.request!!.command == "run $id" }
            rig.until("left") { id !in rig.played.threads }
            assertEquals(LineKind.Code, rig.row(id)!!.line.kind)
        }
        rig.settle()
        assertEquals(4, rig.played.subscribed.size, "each once, and no other thread")
        // Another request: the text goes at once, and the new one is asked for.
        rig.played.shell("""{"kind":"thread.updated","sequence":3,"location":"active","thread":${PlayedMachine.row("a1", PlayedMachine.asks("q9"))}}""")
        rig.until("dropped") { rig.row("a1")!!.request!!.let { it.id == "q9" && it.command == null } }
        rig.until("asked again") { "a1" in rig.played.threads }
    }

    @Test
    fun `at most eight rows of a machine have texts`() {
        val rig = rig().live(*Array(12) { PlayedMachine.row("a$it", """"pendingRuntimeRequest":{"id":"q$it","kind":"command","createdAt":"2026-06-20T00:${10 + it}:00.000Z"}""") })
        repeat(8) {
            rig.until("looked at") { rig.played.threads.isNotEmpty() }
            val id = rig.played.threads.keys.single()
            rig.played.thread(id, PlayedMachine.window(id, request = "q" + id.drop(1)), PlayedMachine.SYNCED)
            rig.until("left") { id !in rig.played.threads }
        }
        Thread.sleep(400)
        rig.settle()
        assertEquals(8, rig.played.subscribed.toSet().size)
        assertEquals(4, rig.rows().count { it.request?.command == null })
    }

    @Test
    fun `a row moves at once, and back when the machine says no`() {
        val rig = rig().live(PlayedMachine.row("t"))
        rig.backend.inbox.dispatch(InboxAction.Settle(key("t")))
        rig.until("moved") { rig.row("t")!!.bucket == Bucket.Settled }
        rig.until("sent") { types(rig) == listOf("thread.settle") }
        rig.onSync { rig.played.sent.single().reply(OutboxReply.Refused("it runs")) }
        rig.until("back") { rig.row("t")!!.bucket == Bucket.Recent }
        rig.until("told") { rig.notices.any { "it runs" in it } }
        // Dropped once the thread was looked up after the refusal.
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t"), PlayedMachine.SYNCED)
        rig.until("nothing left") { rig.onSync { rig.machine.commandsByThread() }.isEmpty() }
        assertEquals(1, rig.notices.size, "told once")
    }

    @Test
    fun `snooze, pin, unread and undo`() {
        val rig = rig().live(PlayedMachine.row("t"))
        val snooze = InboxAction.Snooze(key("t"), System.currentTimeMillis() + 3_600_000)
        rig.backend.inbox.dispatch(snooze)
        rig.until("snoozed") { rig.row("t")!!.bucket == Bucket.Snoozed }
        rig.until("sent") { types(rig) == listOf("thread.snooze") }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(1)) }
        rig.backend.inbox.dispatch(InboxAction.Undo(snooze))
        rig.until("awake") { rig.row("t")!!.bucket == Bucket.Recent }
        rig.until("sent") { types(rig) == listOf("thread.snooze", "thread.unsnooze") }
        rig.onSync { rig.played.sent[1].reply(OutboxReply.Accepted(2)) }
        rig.backend.inbox.dispatch(InboxAction.Pin(key("t"), true))
        rig.until("pinned") { rig.row("t")!!.place.pinned }
        rig.until("sent") { types(rig).last() == "thread.pin" }
    }

    @Test
    fun `a deleted thread is gone and the machine is told at once, and a refusal brings the row back`() {
        val rig = rig().live(PlayedMachine.row("t"))
        rig.backend.inbox.dispatch(InboxAction.Delete(key("t")))
        rig.until("gone") { rig.row("t") == null }
        rig.until("told the machine", 3_000) { types(rig) == listOf("thread.delete") }
        rig.onSync { rig.played.sent.single().reply(OutboxReply.Refused("it runs")) }
        rig.until("back") { rig.row("t") != null }
    }

    @Test
    fun `a snoozed thread wakes by itself`() {
        val rig = rig().live(PlayedMachine.row("t"))
        rig.backend.inbox.dispatch(InboxAction.Snooze(key("t"), System.currentTimeMillis() + 700))
        rig.until("snoozed") { rig.row("t")!!.bucket == Bucket.Snoozed }
        rig.until("awake") { rig.row("t")!!.bucket == Bucket.Recent }
    }

    // Threads

    @Test
    fun `two can look at one thread, and the core is asked once`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val a = ArrayList<ThreadState>()
        val b = ArrayList<ThreadState>()
        val first = rig.onSync { rig.machine.hub.watch("t") { s, _ -> a += s } }
        val second = rig.onSync { rig.machine.hub.watch("t") { s, c -> b += s; if (b.size == 1) assertTrue(c.everything) } }
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t"), PlayedMachine.SYNCED)
        rig.until("both") { a.lastOrNull()?.data != null && b.lastOrNull()?.data != null }
        assertEquals(listOf("t"), rig.played.subscribed.toList())
        rig.onSync { first.close() }
        rig.settle()
        assertTrue("t" in rig.played.threads, "the other still looks")
        rig.onSync { first.close(); second.close() }
        rig.settle()
        assertFalse("t" in rig.played.threads)
        // One that throws does not take the others with it.
        rig.onSync { rig.machine.hub.watch("t") { _, _ -> error("broken") } }
        val c = ArrayList<ThreadState>()
        rig.onSync { rig.machine.hub.watch("t") { s, _ -> c += s } }
        assertTrue(c.isNotEmpty())
    }

    @Test
    fun `the likeliest threads are read before they are opened, one at a time and not while nobody looks`() {
        val rig = rig()
        var looks = false
        val came = java.util.concurrent.CopyOnWriteArrayList<String>()
        rig.backend.inbox.mayReadAhead = { looks }
        rig.backend.inbox.cameAhead = { key, state -> if (state.data != null) came += key.threadId }
        rig.live(PlayedMachine.row("a"), PlayedMachine.row("b", PlayedMachine.asks("r")), PlayedMachine.row("s", "\"settledOverride\":\"settled\",\"settledAt\":\"2026-06-20T00:00:00.000Z\""))
        // The text of its request is read either way.
        rig.until("asked for its text") { "b" in rig.played.threads }
        rig.played.thread("b", PlayedMachine.window("b", request = "r"), PlayedMachine.SYNCED)
        rig.until("left") { rig.played.threads.isEmpty() }
        Thread.sleep(600)
        assertEquals(listOf("b"), rig.played.subscribed.toList())
        looks = true
        rig.backend.inbox.cameBack()
        rig.until("what asks for something comes first") { rig.played.subscribed.size == 2 && "b" in rig.played.threads }
        assertEquals(setOf("b"), rig.played.threads.keys.toSet())
        rig.played.thread("b", PlayedMachine.SYNCED)
        rig.until("the next") { "a" in rig.played.threads }
        rig.played.thread("a", PlayedMachine.window("a"), PlayedMachine.SYNCED)
        rig.until("all are there and left") { came.toList() == listOf("b", "a") && rig.played.threads.isEmpty() }
        rig.backend.inbox.cameBack()
        Thread.sleep(600)
        assertEquals(listOf("b", "b", "a"), rig.played.subscribed.toList(), "nothing is new, and the settled one waits to be opened")
    }

    @Test
    fun `a watcher that came before the machine gets the thread`() {
        val rig = rig()
        val thread = rig.onMain { LiveThread(rig.backend, key("t"), NoTails, isNew = false) }
        val seen = java.util.concurrent.CopyOnWriteArrayList<ViewPhase>()
        val watch = thread.watch { view, _ -> seen += view.phase }
        rig.live(PlayedMachine.row("t"))
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t", run = "run-1"), PlayedMachine.SYNCED)
        rig.until("live") { ViewPhase.Live in seen }
        rig.until("title") { thread.frame.value.title == "T t" && thread.frame.value.project == "reef" && !thread.frame.value.behind }
        rig.onMain { thread.dispatch(dev.terncode.feature.thread.view.ThreadAction.Stop) }
        rig.until("stopped") { types(rig) == listOf("run.interrupt") }
        watch.close()
        rig.until("left") { "t" !in rig.played.threads || rig.onSync { rig.machine.commands("t") }.isNotEmpty() }
    }

    private object NoTails : dev.terncode.feature.thread.view.TailStore {
        override fun read() = null
        override fun write(tail: dev.terncode.feature.thread.view.StoredTail) = Unit
    }

    @Test
    fun `an answer is one command however it is given`() {
        val rig = rig().live(PlayedMachine.row("t", PlayedMachine.asks("q1")))
        rig.onSync {
            giveAnswer(rig.machine, "t", "q1", RequestAnswer.Dismissed) { }
            giveAnswer(rig.machine, "t", "q1", RequestAnswer.Dismissed) { }
        }
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size)
    }

    /** What a machine sends can end the process; then the next one must not do it again by itself. */
    @Test
    fun `a machine the app died on is left alone until the user connects it`() {
        val rig = rig()
        rig.isMarked = true
        rig.bring()
        // The inbox publishes the machine on its own thread after bring().
        fun link() = rig.backend.inbox.state.value.environments.singleOrNull()?.link
        rig.until("paused") { link()?.problem == "The app closed while connecting" }
        rig.backend.foreground()
        rig.onSync { rig.machine.networkChanged() }
        rig.settle()
        assertEquals(0, rig.played.asked)
        rig.onMain { rig.backend.inbox.dispatch(InboxAction.Reconnect("env")) }
        rig.until("connected") { rig.machine.isOnline && link()?.online == true }
    }

    /** An update or a force-stop while it was connecting says nothing about the machine; a crash does. */
    @Test
    fun `only an end by itself counts`() {
        val set = object : dev.terncode.sync.ConnectMark {
            override val isSet get() = true
            override fun set() = Unit
            override fun clear() = Unit
        }
        for ((reason, counts) in listOf(null to true, 4 to true, 5 to true, 6 to true, 3 to true, 2 to true, 10 to false, 11 to false, 16 to false, 8 to false)) {
            assertEquals(counts, OwnFault(set) { LastEnd.wasItself(reason) }.isSet, "$reason")
        }
        var asked = 0
        val none = object : dev.terncode.sync.ConnectMark by dev.terncode.sync.ConnectMark.None {}
        OwnFault(none) { asked++; true }.isSet
        assertEquals(0, asked, "without a mark nobody asks")
    }

    /** One crash while connecting (often on the screen, as the app comes to the front) must not leave every machine off. */
    @Test
    fun `only a second end by itself soon after the first leaves the machine off`() {
        fun end(reason: Int, at: Long) = LastEnd.End(reason, at)
        val crash = 4
        val update = 10
        assertEquals(true, LastEnd.twice(null), "Android does not say")
        assertEquals(false, LastEnd.twice(emptyList()))
        assertEquals(false, LastEnd.twice(listOf(end(crash, 100_000))), "once")
        assertEquals(true, LastEnd.twice(listOf(end(crash, 100_000), end(crash, 40_000))))
        assertEquals(false, LastEnd.twice(listOf(end(crash, 100_000), end(update, 40_000))))
        assertEquals(false, LastEnd.twice(listOf(end(update, 100_000), end(crash, 40_000))))
        assertEquals(false, LastEnd.twice(listOf(end(crash, 20 * 60_000L), end(crash, 0))), "far apart")
    }

    @Test
    fun `a machine that loses the way it is connected over is let go of at once, and nothing goes out any more`() {
        val rig = rig().live(PlayedMachine.row("t"))
        rig.backend.paired(rig.machine.record.copy(routesJson = "[]", isEnabled = false))
        rig.until("let go") { rig.machine.status.state == dev.terncode.sync.SessionState.Idle }
        rig.onSync { rig.machine.submit(dev.terncode.feature.composer.sync.Payloads.pin("t", true)) }
        rig.settle()
        assertTrue(rig.played.sent.isEmpty())
    }

    // Unsent: new threads that have not reached their machine (T3 pending-new-tasks-model.ts)

    private fun unsent(rig: Rig) = rig.backend.inbox.state.value.unsent

    /** A machine that was there and went away; the new-thread screen knows its project. */
    private fun away(rig: Rig): LiveNewThread {
        rig.played.httpThread = { ThreadLoad.Missing }
        val source = rig.onMain { LiveNewThread(rig.backend) }
        rig.until("the models") { source.composer.state.value.run.model.model == "tern-fast" }
        rig.played.lose(comesBack = false)
        // As the inbox says it, a moment after the machine: that is what a launch goes by.
        rig.until("away") { rig.backend.inbox.environment("env")?.link?.online == false }
        return source
    }

    private fun back(rig: Rig) {
        rig.played.isThere = true
        rig.backend.inbox.dispatch(InboxAction.Reconnect("env"))
        rig.until("back") { rig.machine.isOnline }
    }

    @Test
    fun `a new thread queued for an absent machine is listed, sent once when it is back, and then not listed`() {
        val rig = rig().live(PlayedMachine.row("other"))
        val source = away(rig)
        val ref = rig.onMain { source.launch(OutgoingMessage("m1", Draft("Build it\nplease"))) }
        rig.until("listed: ${unsent(rig)}") { unsent(rig).map { it.threadId to it.title } == listOf(ref.threadId to "Build it") }
        assertTrue(rig.played.sent.isEmpty())
        back(rig)
        rig.until("created") { types(rig) == listOf("thread.create") }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(4)) }
        rig.until("its message") { types(rig) == listOf("thread.create", "message.dispatch") }
        rig.until("not listed") { unsent(rig).isEmpty() }
        rig.settle()
        assertEquals(listOf("thread.create", "message.dispatch"), types(rig), "once")
    }

    @Test
    fun `a new thread the line is lost under stays listed until its machine is back`() {
        val rig = rig().live(PlayedMachine.row("other"))
        rig.played.httpThread = { ThreadLoad.Missing }
        val source = rig.onMain { LiveNewThread(rig.backend) }
        rig.until("the models") { source.composer.state.value.run.model.model == "tern-fast" }
        rig.onMain { source.launch(OutgoingMessage("m1", Draft("Build it"))) }
        rig.until("under way") { types(rig) == listOf("thread.create") }
        rig.played.lose(comesBack = false)
        rig.until("listed") { unsent(rig).map { it.title } == listOf("Build it") }
        back(rig)
        rig.until("not listed") { unsent(rig).isEmpty() }
    }

    @Test
    fun `a queued new thread that is deleted leaves the list and is never sent`() {
        val rig = rig().live(PlayedMachine.row("other"))
        val source = away(rig)
        rig.onMain { source.launch(OutgoingMessage("m1", Draft("Build it"))) }
        rig.until("listed") { unsent(rig).size == 1 }
        rig.onMain { rig.backend.inbox.dispatch(InboxAction.DiscardUnsent(unsent(rig).single().key)) }
        rig.until("gone") { unsent(rig).isEmpty() }
        back(rig)
        rig.settle()
        assertTrue(rig.played.sent.isEmpty(), "nothing went: ${types(rig)}")
    }

    @Test
    fun `queued new threads are listed again after the app was killed, from the outbox and from their own file`() {
        val outbox = PlayedOutbox()
        val first = Rig(directory.toFile(), outbox).also { rigs += it }.live(PlayedMachine.row("other"))
        val source = away(first)
        first.onMain { source.launch(OutgoingMessage("m1", Draft("By the outbox"))) }
        // T3's own launch, which waits in memory and in its file.
        val launch = kotlinx.serialization.json.buildJsonObject {
            put("commandId", kotlinx.serialization.json.JsonPrimitive("c2"))
            put("threadId", kotlinx.serialization.json.JsonPrimitive("thread-2"))
            put("projectId", kotlinx.serialization.json.JsonPrimitive("p"))
        }
        first.backend.sends(key("thread-2")).launchOnline(launch, null, "/w", OutgoingMessage("m2", Draft("By launch")))
        first.until("both listed: ${unsent(first)}") { unsent(first).map { it.title }.toSet() == setOf("By the outbox", "By launch") }
        first.close()
        rigs.clear()

        val second = Rig(directory.toFile(), outbox).also { rigs += it }
        second.backend.load()
        second.bring(start = false, isThere = false)
        second.backend.start()
        second.until("both listed again: ${unsent(second)}") { unsent(second).map { it.title }.toSet() == setOf("By the outbox", "By launch") }
        second.onMain { second.backend.inbox.dispatch(InboxAction.DiscardUnsent(unsent(second).first { it.title == "By launch" }.key)) }
        second.until("one left") { unsent(second).map { it.title } == listOf("By the outbox") }
    }
}
