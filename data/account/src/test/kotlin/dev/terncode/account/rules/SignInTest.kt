package dev.terncode.account.rules

import dev.terncode.account.SignInFlow
import dev.terncode.account.SignInFlow.Step
import dev.terncode.account.SignInFlow.Stop
import dev.terncode.connect.Secret
import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0601 points 1 (nothing before it is complete), 2 and 4 (three answers), and every ending of the dialogue. */
class SignInTest {
    private fun Step.choose() = assertTrue(this is Step.Choose, "asked to choose, not ${name()}").let { this as Step.Choose }
    private fun Step.question() = assertTrue(this is Step.Answer, "asked for an answer, not ${name()}").let { this as Step.Answer }
    private fun Step.reason() = (this as? Step.Stopped)?.reason
    private fun Step.name() = this::class.simpleName + (reason()?.let { " $it" } ?: "")

    /** Nothing on the disk, and the dialogue cannot be gone on with. */
    private fun World.assertOver(flow: SignInFlow, text: String? = null) {
        assertEquals(emptySet<Any>(), disk.rows.keys.toSet(), text)
        assertTrue(start().accounts.all().isEmpty(), text)
        assertNothingSent(text) {
            runCatching { flow.choose("password") }
            runCatching { flow.answer(right("password")) }
            runCatching { flow.answer(right("email_code")) }
        }
        assertEquals(emptySet<Any>(), disk.rows.keys.toSet(), text)
    }

    @Test
    fun `the usable methods in their order, and no account is touched to read them`() = world {
        val flow = start().accounts.flow()
        assertNothingSent { start().accounts.flow() }
        assertEquals(listOf("email_code", "password"), flow.methods())
        assertEquals(listOf("/v1/environment"), clerk.seen.map { it.path })
        assertEquals(null, clerk.seen.single().header("authorization"))
        val both = """"email_address":{"enabled":true,"used_for_first_factor":true,"first_factors":["email_code"]}"""
        clerk.environmentBody = """{"user_settings":{"attributes":{"passkey":{"enabled":true,"used_for_first_factor":true,"first_factors":["passkey"]}}}}"""
        assertEquals(emptyList<String>(), start().accounts.flow().methods())
        clerk.environmentBody = """{"user_settings":{"attributes":{"password":{"enabled":false,"used_for_first_factor":true,"first_factors":["password"]},$both}}}"""
        assertEquals(listOf("email_code"), start().accounts.flow().methods())
        // reading: an answer that does not say is a failure, not "no method"; methods() has no Step, so it throws.
        clerk.environmentBody = """{"user_settings":{}}"""
        failure { start().accounts.flow().methods() }
    }

    @Test
    fun `email code, and nothing is stored or sent before it is asked for`() = world {
        val process = start()
        val flow = process.accounts.flow()
        val choice = flow.start(clerk.email).choose()
        assertEquals(listOf("email_code", "password") to (false to false), choice.strategies to (choice.second to choice.newDevice))
        assertTrue(clerk.seen.none { "factor" in it.path }, "no code was asked for by itself")
        assertEquals(clerk.email, clerk.seen.last { it.path == "/v1/client/sign_ins" }.form["identifier"])
        val question = flow.choose("email_code").question()
        assertEquals(Triple("email_code", false, 3), Triple(question.strategy, question.wrong, question.left))
        assertEquals(1, clerk.count("/v1/client/sign_ins/sia_1/prepare_first_factor"))
        assertEquals(0, disk.changes.get(), "nothing is stored before it is complete")
        val done = flow.answer(Secret(clerk.emailCode)) as Step.Done
        assertEquals(1, clerk.count("/v1/client/sign_ins/sia_1/attempt_first_factor"))
        val stored = disk.of(done.account.id)
        assertEquals(setOf("device", "client", "session", "email"), stored.keys)
        assertEquals(setOf(done.account.id), disk.rows.keys.map { it.first }.toSet())
        assertEquals("acc-1", done.account.id)
        // Whole also for the next process, and by account id and email the same.
        val later = start().accounts.all().single()
        assertEquals(done.account.id to clerk.email, later.id to later.email)
        assertEquals(clerk.email, done.account.email)
        assertEquals(2, later.machines().size)
    }

    @Test
    fun `password sends no code, and one method is still a choice`() = world {
        clerk.firstFactors = listOf("password")
        val flow = start().accounts.flow()
        // reading: one method is asked for too, so that nothing is sent by itself.
        assertEquals(listOf("password"), flow.start(clerk.email).choose().strategies)
        flow.choose("password").question()
        assertTrue(clerk.seen.none { "factor" in it.path })
        assertTrue(flow.answer(Secret(clerk.password)) is Step.Done)
        assertEquals(mapOf("strategy" to "password", "password" to clerk.password), clerk.seen.single { "factor" in it.path }.form)
    }

    @Test
    fun `second factors and the new device check`() {
        for ((status, strategy) in listOf("needs_second_factor" to "totp", "needs_second_factor" to "backup_code", "needs_second_factor" to "email_code", "needs_client_trust" to "email_code")) world {
            clerk.afterFirst = status
            clerk.secondFactors = listOf("phone_code", strategy)
            val flow = start().accounts.flow()
            flow.start(clerk.email)
            flow.choose("password")
            val choice = flow.answer(Secret(clerk.password)).choose()
            assertEquals(listOf(strategy) to (true to (status == "needs_client_trust")), choice.strategies to (choice.second to choice.newDevice))
            assertTrue(clerk.seen.none { "second_factor" in it.path }, "not by itself")
            assertEquals(strategy, flow.choose(strategy).question().strategy)
            assertEquals(if (strategy == "email_code") 1 else 0, clerk.seen.count { it.path.endsWith("prepare_second_factor") })
            assertEquals(0, disk.changes.get(), "half signed in is not signed in")
            assertTrue(flow.answer(right(strategy)) is Step.Done, "$status $strategy")
            assertEquals(1, start().accounts.all().size)
        }
    }

    @Test
    fun `no usable method, an unknown step, an unknown email`() {
        fun ending(stop: Stop, knobs: FakeClerk.() -> Unit) = world {
            clerk.knobs()
            val flow = start().accounts.flow()
            assertEquals(stop, drive(flow).reason())
            assertOver(flow, "$stop")
        }
        ending(Stop.NoUsableMethod) { firstFactors = listOf("oauth_google", "passkey") }
        ending(Stop.NoUsableMethod) { afterFirst = "needs_second_factor"; secondFactors = listOf("phone_code") }
        ending(Stop.NoUsableMethod) { afterFirst = "needs_client_trust"; secondFactors = listOf("phone_code") }
        for (step in listOf("needs_new_password", "needs_identifier", "needs_moon_phase")) ending(Stop.Unsupported) { afterFirst = step }
        ending(Stop.Unsupported) { refuseAttempt = FakeClerk.error(400, "captcha_missing_token") }
        ending(Stop.Refused) { refuseAttempt = FakeClerk.error(403, "not_allowed_access") }
        world {
            val flow = start().accounts.flow()
            assertEquals(Stop.Refused, flow.start("someone.else@example.invalid").reason())
            assertOver(flow)
        }
    }

    /** "complete" without the session it made is no sign-in: there would be nothing to sign out of. */
    @Test
    fun `complete without a session is not complete`() = world {
        val flow = start().accounts.flow()
        flow.start(clerk.email)
        flow.choose("password")
        clerk.signInBody = """{"response":{"id":"sia_1","status":"complete","created_session_id":null},"client":{"id":"client_1","sessions":[]}}"""
        assertTrue(flow.answer(Secret(clerk.password)) is Step.Stopped)
        assertOver(flow)
    }

    @Test
    fun `three wrong answers in all, whichever way they are given`() {
        world {
            val flow = start().accounts.flow()
            flow.start(clerk.email)
            flow.choose("password")
            for (left in listOf(2, 1)) {
                val again = flow.answer(Secret("wrong-password")).question()
                assertEquals(Triple("password", true, left), Triple(again.strategy, again.wrong, again.left))
            }
            assertEquals(Stop.TooManyWrong, flow.answer(Secret("wrong-password")).reason())
            assertEquals(3, clerk.seen.count { it.path.endsWith("attempt_first_factor") })
            assertOver(flow)
        }
        world {
            // reading: another method may be chosen instead of answering, and the count goes on.
            val flow = start().accounts.flow()
            flow.start(clerk.email)
            flow.choose("password")
            flow.answer(Secret("wrong-password"))
            assertEquals(2, flow.choose("email_code").question().left)
            assertEquals(1, flow.answer(Secret("000000")).question().left)
            assertEquals(Stop.TooManyWrong, flow.answer(Secret("000000")).reason())
            assertOver(flow)
        }
        world {
            clerk.afterFirst = "needs_second_factor"
            clerk.secondFactors = listOf("totp")
            val flow = start().accounts.flow()
            flow.start(clerk.email)
            flow.choose("password")
            flow.answer(Secret("wrong-password"))
            flow.answer(Secret(clerk.password)).choose()
            assertEquals(2, flow.choose("totp").question().left)
            assertEquals(1, flow.answer(Secret("000000")).question().left)
            assertEquals(Stop.TooManyWrong, flow.answer(Secret("000000")).reason())
            assertOver(flow)
        }
    }

    @Test
    fun `a wrong answer and then the right one`() = world {
        val flow = start().accounts.flow()
        flow.start(clerk.email)
        flow.choose("email_code")
        assertTrue(flow.answer(Secret("000000")).question().wrong)
        assertEquals(0, disk.changes.get())
        assertTrue(flow.answer(Secret(clerk.emailCode)) is Step.Done)
        assertEquals(1, clerk.seen.count { it.path.endsWith("prepare_first_factor") }, "the code is not sent a second time by itself")
    }

    @Test
    fun `no answer goes out before the client is named`() {
        world {
            clerk.sendsClient = false
            clerk.clientOnGet = false
            val flow = start().accounts.flow()
            assertEquals(Stop.NotNamed, flow.start(clerk.email).reason())
            assertTrue(clerk.seen.none { "factor" in it.path })
            assertOver(flow)
        }
        // Named by the bare GET only, or by the sign-in only: either is enough.
        for (byGet in listOf(true, false)) world {
            clerk.sendsClient = !byGet
            clerk.clientOnGet = byGet
            var named = false
            clerk.before { r -> if (r.path.endsWith("_factor")) assertTrue(named); null }
            val inner = clerk.handler
            clerk.handler = { r -> inner(r).also { if ("\"id\":\"client_1\"" in it.body) named = true } }
            val process = start()
            val account = signIn(process)
            assertTrue(named)
            assertEquals(Secret("client_1"), disk.of(account.id)["client"], "by GET: $byGet")
        }
    }

    @Test
    fun `cancelled at each stage, nothing stays and nothing more is sent`() {
        for (stage in 0..5) world {
            clerk.afterFirst = "needs_client_trust"
            clerk.secondFactors = listOf("email_code")
            val flow = start().accounts.flow()
            val steps = listOf({ flow.methods() }, { flow.start(clerk.email) }, { flow.choose("password") }, { flow.answer(Secret(clerk.password)) }, { flow.choose("email_code") })
            steps.take(stage).forEach { it() }
            assertNothingSent("$stage") { flow.cancel() }
            assertOver(flow, "$stage")
            assertEquals(emptyList<Any>(), disk.written.toList(), "$stage")
        }
    }

    private val requests = listOf("/v1/client", "/v1/client/sign_ins", "/prepare_first_factor", "/attempt_first_factor", "/prepare_second_factor", "/attempt_second_factor")

    private fun hits(path: String, request: String) = if (request.startsWith("/v1")) path == request else path.endsWith(request)

    /** Each request of a sign-in meets each trouble; it is asked once, and a second sign-in afterwards works. */
    @Test
    fun `each request refused, failed, cut off or held back`() {
        val troubles = listOf<Pair<Set<Stop>, (Answer) -> Answer>>(
            setOf(Stop.Refused) to { _ -> FakeClerk.error(401, "authentication_invalid") },
            // reading: a service that fails is either of the two, but not one of the others.
            setOf(Stop.Offline, Stop.Refused) to { _ -> Answer(502, "<html>") },
            setOf(Stop.Offline, Stop.Refused) to { _ -> Answer(500, """{"errors":[{"code":"internal_clerk_error"}]}""") },
            setOf(Stop.Offline) to { answer -> answer.lost() },
            setOf(Stop.WaitFirst) to { _ -> FakeClerk.error(429, "too_many_requests", mapOf("retry-after" to "30")) },
        )
        for (request in requests) for ((i, trouble) in troubles.withIndex()) world {
            val text = "$request trouble $i"
            clerk.afterFirst = "needs_client_trust"
            clerk.secondFactors = listOf("email_code")
            val flow = start().accounts.flow()
            val fault = Fault(clerk, { hits(it, request) }, trouble.second)
            val end = drive(flow)
            assertEquals(1, clerk.seen.count { hits(it.path, request) }, text)
            fault.restore()
            millis += 31_000
            if (end is Step.Done) {
                // reading: the last answer may have signed in although its reply says nothing. Looking that up is allowed, and then it is a whole account.
                assertTrue(request == "/attempt_second_factor" && i in 1..3, text)
                assertEquals(setOf("device", "client", "session", "email"), disk.of(end.account.id).keys, text)
                assertEquals(2, end.account.machines().size, text)
                return@world
            }
            assertTrue(end.reason() in trouble.first, "$text: ${end.name()}")
            assertOver(flow, text)
            assertTrue(drive(start().accounts.flow()) is Step.Done, text)
        }
    }

    @Test
    fun `unreachable is offline`() = world {
        clerk.close()
        val flow = start().accounts.flow()
        assertEquals(Stop.Offline, flow.start(clerk.email).reason())
        assertOver(flow)
        failure { start().accounts.flow().methods() }
    }

    @Test
    fun `two dialogues are two accounts`() = world {
        val process = start()
        val first = process.accounts.flow()
        val second = process.accounts.flow()
        first.start(clerk.email)
        second.start(clerk.email)
        first.choose("password")
        second.choose("password")
        val a = (first.answer(Secret(clerk.password)) as Step.Done).account
        val b = (second.answer(Secret(clerk.password)) as Step.Done).account
        assertNotEquals(a.id, b.id)
        for (key in listOf("device", "client", "session")) assertNotEquals(disk.of(a.id)[key], disk.of(b.id)[key], key)
        assertEquals(setOf(a.id, b.id), start().accounts.all().map { it.id }.toSet())
        // reading: the second one, stopped half way, is nothing to the first.
        val third = process.accounts.flow().apply { start(clerk.email); cancel() }
        assertNothingSent { runCatching { third.choose("password") } }
        assertFalse(disk.of(a.id).isEmpty() || disk.of(b.id).isEmpty())
    }
}
