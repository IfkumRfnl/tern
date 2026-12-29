package dev.terncode.sync

import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxKey
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.RefusalKind
import dev.terncode.testing.outbox.AnswerRequest
import dev.terncode.testing.outbox.CreateThread
import dev.terncode.testing.outbox.Intent
import dev.terncode.testing.outbox.OutboxChangesSuite
import dev.terncode.testing.outbox.OutboxCreateSuite
import dev.terncode.testing.outbox.OutboxDamagedRowSuite
import dev.terncode.testing.outbox.OutboxErrorSuite
import dev.terncode.testing.outbox.OutboxExitSuite
import dev.terncode.testing.outbox.OutboxFailedLookUpSuite
import dev.terncode.testing.outbox.OutboxFaultSuite
import dev.terncode.testing.outbox.OutboxLookUpSuite
import dev.terncode.testing.outbox.OutboxPorts
import dev.terncode.testing.outbox.OutboxRefusalSuite
import dev.terncode.testing.outbox.OutboxRejectedSuite
import dev.terncode.testing.outbox.OutboxRequestSuite
import dev.terncode.testing.outbox.OutboxRulesSuite
import dev.terncode.testing.outbox.OutboxSendAgainSuite
import dev.terncode.testing.outbox.OutboxSettlingSuite
import dev.terncode.testing.outbox.OutboxSizeSuite
import dev.terncode.testing.outbox.OutboxTimeSuite
import dev.terncode.testing.outbox.OutboxUnderTest
import dev.terncode.testing.outbox.OutboxUserSuite
import dev.terncode.testing.outbox.OutboxWindowSuite
import dev.terncode.testing.outbox.OutgoingCommand
import dev.terncode.testing.outbox.Reply
import dev.terncode.testing.outbox.SendMessage
import dev.terncode.testing.outbox.ShownCommand
import dev.terncode.testing.outbox.Status
import dev.terncode.testing.outbox.StopRun
import dev.terncode.testing.outbox.StoredCommand
import dev.terncode.testing.outbox.Wanted
import dev.terncode.testing.outbox.ThreadFacts
import dev.terncode.testing.session.EnvironmentSuite
import dev.terncode.testing.session.CommitSuite
import dev.terncode.testing.session.LoneCommitSuite
import dev.terncode.testing.session.LoneSessionEndSuite
import dev.terncode.testing.session.LoneSessionSuite
import dev.terncode.testing.session.LookUpPagesSuite
import dev.terncode.testing.session.NeverDecodesSuite
import dev.terncode.testing.session.PageLimitSuite
import dev.terncode.testing.session.SessionEndSuite
import dev.terncode.testing.session.SessionSuite
import dev.terncode.testing.session.SlowLookUpSuite
import dev.terncode.testing.session.StoreRetrySuite
import dev.terncode.testing.suite.DecoderSuite
import dev.terncode.testing.suite.RecordedSuite
import dev.terncode.testing.suite.ShellGoldenSuite
import dev.terncode.testing.suite.ShellPropertySuite
import dev.terncode.testing.suite.ThreadGoldenSuite
import dev.terncode.testing.suite.ThreadPropertySuite
import dev.terncode.testing.suite.WorkPageSuite

class ThreadGoldenTest : ThreadGoldenSuite(::CoreAdapter)

class ShellGoldenTest : ShellGoldenSuite(::CoreAdapter)

class RecordedTest : RecordedSuite(::CoreAdapter)

class WorkPageTest : WorkPageSuite(::CoreAdapter)

class ThreadPropertyTest : ThreadPropertySuite(::CoreAdapter)

class ShellPropertyTest : ShellPropertySuite(::CoreAdapter)

class DecoderTest : DecoderSuite(::CoreAdapter)

class SessionTest : SessionSuite(::EnvironmentAdapter)

class SessionEndTest : SessionEndSuite(::EnvironmentAdapter)

class EnvironmentTest : EnvironmentSuite(::EnvironmentAdapter)

class CommitTest : CommitSuite(::EnvironmentAdapter)

class LookUpPagesTest : LookUpPagesSuite(::EnvironmentAdapter)

class PageLimitTest : PageLimitSuite(::EnvironmentAdapter)

class SlowLookUpTest : SlowLookUpSuite(::EnvironmentAdapter)

class StoreRetryTest : StoreRetrySuite(::EnvironmentAdapter)

class NeverDecodesTest : NeverDecodesSuite(::EnvironmentAdapter)

class LoneCommitTest : LoneCommitSuite(::LoneAdapter)

class LoneSessionEndTest : LoneSessionEndSuite(::LoneAdapter)

class LoneSessionTest : LoneSessionSuite(::LoneAdapter)

class OutboxRulesTest : OutboxRulesSuite(::OutboxAdapter)

class OutboxUserTest : OutboxUserSuite(::OutboxAdapter)

class OutboxFaultTest : OutboxFaultSuite(::OutboxAdapter)

class OutboxLookUpTest : OutboxLookUpSuite(::OutboxAdapter)

class OutboxRequestTest : OutboxRequestSuite(::OutboxAdapter)

class OutboxErrorTest : OutboxErrorSuite(::OutboxAdapter)

class OutboxDamagedRowTest : OutboxDamagedRowSuite(::OutboxAdapter)

class OutboxChangesTest : OutboxChangesSuite(::OutboxAdapter)

class OutboxWindowTest : OutboxWindowSuite(::OutboxAdapter)

class OutboxSendAgainTest : OutboxSendAgainSuite(::OutboxAdapter)

class OutboxRefusalTest : OutboxRefusalSuite(::OutboxAdapter)

class OutboxRejectedTest : OutboxRejectedSuite(::OutboxAdapter)

class OutboxFailedLookUpTest : OutboxFailedLookUpSuite(::OutboxAdapter)

class OutboxSizeTest : OutboxSizeSuite(::OutboxAdapter)

class OutboxTimeTest : OutboxTimeSuite(::OutboxAdapter)

class OutboxCreateTest : OutboxCreateSuite(::OutboxAdapter)

class OutboxSettlingTest : OutboxSettlingSuite(::OutboxAdapter)

class OutboxExitTest : OutboxExitSuite(::OutboxAdapter)

/** Between the words of the suites and those of the code. */
object Words {
    fun out(c: OutboxCommand) = OutgoingCommand(c.commandId, c.threadId, c.messageId, c.payload)

    fun out(row: OutboxRow) = StoredCommand(out(row.command), row.state)

    fun row(s: StoredCommand) = OutboxRow(OutboxCommand(s.command.commandId, s.command.threadId, s.command.messageId, s.command.payload), s.state)

    fun new(wanted: Wanted) = when (wanted) {
        is SendMessage -> NewCommand(wanted.threadId, Effect.Message) { _, _ -> wanted.text }
        is AnswerRequest -> NewCommand(wanted.threadId, Effect.Request(wanted.requestId)) { _, _ -> "${wanted.requestId} ${wanted.decision}" }
        is StopRun -> NewCommand(wanted.threadId, Effect.Receipt) { _, _ -> "stop ${wanted.runId}" }
        is CreateThread -> NewCommand(wanted.threadId, Effect.Create) { _, _ -> "create ${wanted.title}" }
    }

    fun reply(reply: Reply) = when (reply) {
        is Reply.Accepted -> OutboxReply.Accepted(reply.sequence)
        is Reply.Refused -> OutboxReply.Refused(reply.message, RefusalKind.valueOf(reply.kind.name))
    }

    fun store(of: dev.terncode.testing.outbox.OutboxStore) = object : dev.terncode.sync.outbox.OutboxStore {
        override fun writeAll(rows: List<OutboxRow>) = of.writeAll(rows.map(::out))

        override fun delete(commandId: String) = of.delete(commandId)

        override fun readAll() = of.readAll().map(::row)

        override fun keys() = of.keys().map { OutboxKey(it.commandId, it.threadId) }

        override fun read(commandId: String) = of.read(commandId)?.let(::row)
    }
}

class OutboxAdapter(ports: OutboxPorts) : OutboxUnderTest {
    private val outbox = Outbox(
        dev.terncode.sync.outbox.OutboxPorts(
            object : dev.terncode.sync.outbox.OutboxTransport {
                override fun send(command: OutboxCommand) = ports.transport.send(Words.out(command))

                override fun wantsThread(threadId: String) = ports.transport.wantsLookUp(threadId)

                override fun replyOverdue(commandId: String) = ports.transport.replyOverdue(commandId)
            },
            Words.store(ports.store),
            ports.clock::nowMillis,
            ports.ids::next,
            ports.listener::changed,
            serverMillis = ports.clock::serverMillis,
        ),
    )

    override fun submit(intent: Intent): String = outbox.submit(Words.new(intent))

    override fun stop(stop: StopRun): String = outbox.submit(Words.new(stop))

    override fun create(create: CreateThread): String = outbox.submit(Words.new(create))

    override fun retry(commandId: String) = outbox.retry(commandId)

    override fun sendAgain(commandId: String) = outbox.sendAgain(commandId)

    override fun discard(commandId: String) = outbox.discard(commandId)

    override fun connected() = outbox.connected()

    override fun disconnected() = outbox.disconnected()

    override fun synchronized(threadId: String, facts: ThreadFacts) = outbox.synchronized(threadId, Facts(facts))

    override fun observed(threadId: String, facts: ThreadFacts) = outbox.observed(threadId, Facts(facts))

    override fun gone(threadId: String) = outbox.gone(threadId)

    override fun cannotLookUp(threadId: String) = outbox.cannotLookUp(threadId)

    override fun lookUpFailed(threadId: String) = outbox.lookUpFailed(threadId)

    override fun refusal(commandId: String) = outbox.refusal(commandId)

    override fun reply(commandId: String, reply: Reply) = outbox.reply(commandId, Words.reply(reply))

    override fun tick() = outbox.tick()

    override fun status(commandId: String) = outbox.status(commandId)?.let { Status.valueOf(it.name) }

    override fun commands() = outbox.commands()

    override fun list(threadId: String) = outbox.list(threadId).map { ShownCommand(it.command.commandId, Status.valueOf(it.status.name), it.command.payload) }

    private class Facts(private val facts: ThreadFacts) : dev.terncode.sync.outbox.ThreadFacts {
        override val sequence get() = 0L

        override fun hasMessage(messageId: String) = messageId in facts.messageIds

        override fun isPending(requestId: String) = requestId in facts.pendingRequestIds

        override fun showsAllSince(serverMillis: Long?) = facts.isComplete || (serverMillis != null && facts.oldestAt?.let { it < serverMillis } == true)
    }
}
