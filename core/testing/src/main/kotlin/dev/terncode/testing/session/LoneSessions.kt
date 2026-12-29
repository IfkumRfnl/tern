package dev.terncode.testing.session

import dev.terncode.testing.outbox.Intent
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.Status

/** Sessions with nothing around them: opening one ends another of the same thread, as an environment would. */
internal class LoneSessions(private val ports: EnvironmentPorts, private val factory: LoneSessionFactory) : EnvironmentUnderTest {
    private class Open(val threadId: String, val session: LoneSessionUnderTest)

    private val sessions = ArrayList<Open>()
    private var isConnected = false

    override fun connected() {
        isConnected = true
        sessions.toList().forEach { it.session.connected() }
    }

    override fun disconnected() {
        isConnected = false
        sessions.toList().forEach { it.session.disconnected() }
    }

    override fun open(threadId: String, watcher: ThreadWatcher): SessionUnderTest {
        sessions.filter { it.threadId == threadId }.forEach { end(it) }
        val open = Open(threadId, factory.open(ports, threadId, watcher)).also { sessions += it }
        if (isConnected) open.session.connected()
        return object : SessionUnderTest by open.session {
            override fun close() = end(open)
        }
    }

    private fun end(open: Open) {
        sessions -= open
        open.session.close()
    }

    override fun submit(intent: Intent): String = noOutbox()

    override fun retry(commandId: String): Unit = noOutbox()

    override fun discard(commandId: String): Boolean = noOutbox()

    override fun reply(commandId: String, reply: Reply): Unit = noOutbox()

    override fun status(commandId: String): Status = noOutbox()

    private fun noOutbox(): Nothing = error("there is no outbox here")
}

private fun alone(factory: LoneSessionFactory) = EnvironmentFactory { ports -> LoneSessions(ports, factory) }

/** The suites of decision 008.10 and 008.11 once more, without an environment that keeps what a closed session says from whoever watches. */
abstract class LoneSessionSuite(factory: LoneSessionFactory) : SessionSuite(alone(factory))

abstract class LoneSessionEndSuite(factory: LoneSessionFactory) : SessionEndSuite(alone(factory))

abstract class LoneCommitSuite(factory: LoneSessionFactory) : CommitSuite(alone(factory))
