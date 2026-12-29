package dev.terncode.live

import dev.terncode.feature.settings.DiagnosisCheck
import dev.terncode.net.KnownRoute
import dev.terncode.net.Routes
import dev.terncode.store.EnvironmentRecord
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MachineSwitchTest {
    private val desk = EnvironmentRecord("env", "Desk", Routes.encode(listOf(KnownRoute("https://192.0.2.1:9/"))))

    @Test
    fun `a machine switched off keeps its ways and stays listed, and switches on again`() {
        val off = MachineSwitch.switched(desk, on = false, now = 5)!!
        assertFalse(off.isEnabled)
        assertEquals(desk.routesJson, off.routesJson)
        assertTrue(MachineSwitch.isOff(off))
        assertNull(MachineSwitch.switched(off, on = false, now = 6), "nothing to write when it is off already")
        assertTrue(MachineSwitch.switched(off, on = true, now = 7)!!.isEnabled)
        // One a sign-out took has no way left: it is not one the user switched off.
        assertFalse(MachineSwitch.isOff(desk.copy(isEnabled = false, routesJson = Routes.encode(emptyList()))))
    }

    @Test
    fun `a connected machine has no diagnosis, and the copied text names no address`() {
        assertNull(Diagnoses.of("Desk", SessionStatus(SessionState.Ready), false, listOf("Local network"), null, "1"))
        val d = Diagnoses.of("Desk", SessionStatus(SessionState.Backoff, problem = SessionProblem.Unreachable), false, listOf("Local network"), "0.9", "1")!!
        assertEquals(DiagnosisCheck("Desk answers", false), d.checks[1])
        assertFalse("192.0.2.1" in d.text("Desk"))
    }
}
