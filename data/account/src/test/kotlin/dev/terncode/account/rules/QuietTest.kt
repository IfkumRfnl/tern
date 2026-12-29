package dev.terncode.account.rules

import dev.terncode.account.SignInFlow.Step
import dev.terncode.account.T3Account
import dev.terncode.connect.Secret
import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0601 point 5: nothing secret, no email and no address in exceptions, logs or `toString`. */
class QuietTest {
    private val said = CopyOnWriteArrayList<String>()

    /** What it prints as, or how it ended. */
    private fun <T> note(call: () -> T): T? {
        val result = runCatching(call)
        result.onSuccess { said.add("$it") }.onFailure { said.add(it.stackTraceToString()) }
        return result.getOrNull()
    }

    private fun World.walk(account: T3Account) {
        note { account.machines() }?.forEach { machine ->
            said.add("$machine")
            note { account.machineToken(machine) }
        }
        said.add("$account")
    }

    private fun World.dialogue(process: Process) {
        val flow = process.accounts.flow()
        said.add("$flow ${process.accounts} ${process.ports}")
        note { flow.methods() }
        var step = note { flow.start(clerk.email) }
        note { flow.answer(Secret("wrong-password-synthetic")) }
        for (i in 0..6) step = when (val s = step) {
            is Step.Choose -> note { flow.choose(s.strategies.first()) }
            is Step.Answer -> note { flow.answer(if (s.wrong || s.strategy == "totp") right(s.strategy) else Secret("wrong-answer-synthetic")) }
            else -> break
        }
        note { flow.choose("no-such-method") }
        (step as? Step.Done)?.let { done -> walk(done.account); note { done.account.signOut() } }
    }

    private fun World.forbidden(): List<String> = (heard.map { it.reveal() } + clerk.issued + relay.issued + machine.issued + second.issued + disk.written.filter { it.second.startsWith("machine:") }.map { it.third.reveal() } +
        listOf(clerk.email, "synthetic.person", "example.invalid", "127.0.0.1", clerk.password, clerk.emailCode, clerk.totp, "wrong-password-synthetic", "wrong-answer-synthetic", "user_synthetic", key.export().reveal())).distinct()

    private fun World.assertQuiet(text: String, printed: String) {
        val secrets = forbidden()
        for (line in said + printed) for (secret in secrets) assertFalse(secret in line, "$text: \"${secret.take(5)}...\" was said in: ${line.take(60)}")
        said.clear()
    }

    /** Standard output, error and java.util.logging as it is set (OkHttp names hosts at its own FINE level, which is off). */
    private fun captured(action: () -> Unit): String {
        val bytes = ByteArrayOutputStream()
        val (out, err) = System.out to System.err
        val root = Logger.getLogger("")
        val listener = object : Handler() {
            override fun publish(record: LogRecord) { bytes.write("${record.message} ${record.parameters?.joinToString()} ${record.thrown?.stackTraceToString()}".toByteArray()) }
            override fun flush() = Unit
            override fun close() = Unit
        }
        val print = PrintStream(bytes, true)
        System.setOut(print)
        System.setErr(print)
        root.addHandler(listener)
        try {
            action()
        } finally {
            root.removeHandler(listener)
            System.setOut(out)
            System.setErr(err)
        }
        return bytes.toString()
    }

    @Test
    fun `a whole life, quietly`() = world {
        clerk.afterFirst = "needs_second_factor"
        clerk.secondFactors = listOf("totp")
        val printed = captured {
            dialogue(start())
            val account = signIn(start())
            walk(account)
            millis += 3_400_000
            walk(start().accounts.all().single())
            clerk.sessions.keys.forEach { clerk.sessions[it] = "removed" }
            millis += 3_400_000
            walk(account)
            note { account.signOut() }
        }
        assertTrue(said.size > 20)
        assertQuiet("life", printed)
    }

    /** The other side says back what it was told, in every field we look at, or gives us something to trip over. */
    @Test
    fun `every request answered with our own secrets, garbage or nothing`() {
        val troubles = listOf<World.(String, String) -> Answer>(
            { mine, _ -> Answer(400, """{"errors":[{"code":"$mine","message":"$mine"}],"code":"$mine","reason":"$mine","dpopFailureReason":"$mine","traceId":"$mine"}""") },
            { mine, _ -> Answer(200, """{"response":{"id":"$mine/..","status":"$mine","supported_first_factors":[{"strategy":"$mine"}]},"jwt":"$mine","environments":[{"environmentId":"$mine"}],"access_token":"$mine","token_type":"$mine","scope":"$mine","environmentId":"$mine"}""") },
            { mine, _ -> Answer(200, "not json $mine ${machine.origin}") },
            { mine, _ -> Answer(302, "", mapOf("location" to "${machine.origin}/$mine")) },
            { _, body -> Answer(200, body).lost() },
            { _, body -> Answer(200, body, announces = 1L shl 30) },
            // Values no Secret and no header can hold.
            { _, _ -> Answer(200, """{"jwt":"a\nb","access_token":"a\nb","token_type":"DPoP","expires_in":60,"scope":"environment:connect environment:status","credential":"","environmentId":"${machine.id}","endpoint":{"httpBaseUrl":"${machine.origin}"}}""") },
            { _, _ -> Answer(200, """{"jwt":"é\u0001","access_token":"é\u0001","token_type":"DPoP","expires_in":60,"scope":"environment:connect environment:status","credential":"é","environmentId":"${machine.id}","endpoint":{"httpBaseUrl":"${machine.origin}"}}""") },
        )
        val requests = listOf("/v1/environment", "/v1/client", "/v1/client/sign_ins", "_factor", "/remove", SESSION_TOKEN, MACHINES, EXCHANGE, "/connect", "/.well-known/t3/environment", MACHINE_TOKEN)
        for (request in requests) for ((i, trouble) in troubles.withIndex()) world {
            val printed = captured {
                val process = start()
                val account = signIn(process)
                note { account.machines() }
                millis += 1_900_000
                for (server in servers) server.before { r ->
                    val mine = r.header("authorization")?.substringAfter(' ') ?: r.form["password"] ?: r.form["code"] ?: r.form["identifier"] ?: r.form["subject_token"] ?: machine.origin
                    if (r.path.endsWith(request)) trouble(mine, r.body) else null
                }
                dialogue(start())
                walk(account)
                note { account.signOut() }
            }
            assertQuiet("$request, trouble $i", printed)
        }
    }

    @Test
    fun `a disk that fails or a service that is not there says nothing either`() {
        for (n in 0..8) world {
            val printed = captured {
                val process = start(FakeVault(disk, fails = { it >= n }))
                dialogue(process)
                note { process.accounts.all() }?.forEach { walk(it); note { it.signOut() } }
            }
            assertQuiet("disk fails from change $n", printed)
        }
        world {
            val printed = captured {
                val account = signIn(start())
                val one = note { account.machines() }!!.first()
                servers.forEach { it.close() }
                millis += 1_900_000
                note { account.machineToken(one) }
                dialogue(start())
                walk(account)
                note { account.signOut() }
            }
            assertQuiet("not there", printed)
        }
        world {
            clerk.refuseAttempt = FakeClerk.error(429, "too_many_requests", mapOf("retry-after" to "30"))
            assertQuiet("held", captured { dialogue(start()); dialogue(start()) })
        }
    }
}
