package dev.terncode.account.rules

import dev.terncode.account.SignInFlow
import dev.terncode.account.SignInFlow.Step
import dev.terncode.account.SignInFlow.Stop
import dev.terncode.connect.Secret
import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0601 point 4: a time Clerk names is kept. */
class HoldTest {
    @Test
    fun `a named time is kept also after a restart`() = world {
        val flow = start().accounts.flow()
        flow.start(clerk.email)
        flow.choose("password")
        val fault = Fault(clerk, { it.endsWith("attempt_first_factor") }) { FakeClerk.error(429, "too_many_requests", mapOf("retry-after" to "600")) }
        assertEquals(Stop.WaitFirst, flow.answer(Secret(clerk.password)).let { (it as? Step.Stopped)?.reason })
        fault.restore()
        assertKept(flow, 600)
    }

    /** reading: what must be kept is kept by the same means as the 429 (the holds of ConnectHttp) or in the vault; both survive here. */
    @Test
    fun `Clerk's lock is kept like a named time`() {
        for (status in listOf(403, 422)) world {
            val flow = start().accounts.flow()
            flow.start(clerk.email)
            flow.choose("password")
            clerk.refuseAttempt = Answer(status, """{"errors":[{"code":"user_locked","meta":{"lockout_expires_in_seconds":1800}}]}""")
            assertEquals(Stop.WaitFirst, flow.answer(Secret(clerk.password)).let { (it as? Step.Stopped)?.reason })
            clerk.refuseAttempt = null
            assertKept(flow, 1800)
        }
    }

    private fun World.assertKept(stopped: SignInFlow, seconds: Int) {
        for (wait in listOf(0L, seconds * 1000L - 2000)) {
            millis += wait
            assertNothingSent("the dialogue itself") { runCatching { stopped.answer(Secret(clerk.password)) }; runCatching { stopped.choose("password") } }
            assertNothingSent("after a restart") {
                val again = start().accounts.flow()
                failure { again.methods() }
                assertEquals(Stop.WaitFirst, again.start(clerk.email).let { (it as? Step.Stopped)?.reason })
            }
        }
        millis += 3000
        assertTrue(drive(start().accounts.flow()) is Step.Done)
    }
}
