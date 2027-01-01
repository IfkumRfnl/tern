// The cases of T3 Code apps/mobile/src/features/home/home-empty-state.test.ts at 2fe9f932 (MIT, see NOTICE), and the
// branches of client-runtime state/workspace.ts deriveEmptyState they come from. The case of a phone without network is
// left out: the inbox does not know the network.
package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.HomeEmpty
import dev.terncode.feature.inbox.model.InboxEnvironment
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.model.MachineLink
import dev.terncode.feature.inbox.model.homeEmpty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HomeEmptyTest {
    private fun env(status: LinkStatus, problem: String = "", shown: Boolean = true) =
        InboxEnvironment("e", "corex", MachineKind.Desktop, 0, MachineLink(status, problem = problem), shown)

    private fun of(e: HomeEmpty) = Triple(e.title, e.loading, e.addMachine)

    @Test
    fun `waits for a connected environment's first shell snapshot`() {
        assertEquals(Triple("Loading threads", true, false), of(homeEmpty(listOf(env(LinkStatus.Online)), loaded = false, projects = 0, anyThread = false)))
    }

    @Test
    fun `no machine, one that connects, one that is down`() {
        assertEquals(Triple("No environments connected", false, true), of(homeEmpty(emptyList(), loaded = false, projects = 0, anyThread = false)))
        assertEquals(Triple("Connecting to environment", true, false), of(homeEmpty(listOf(env(LinkStatus.Connecting)), loaded = false, projects = 0, anyThread = false)))
        val down = homeEmpty(listOf(env(LinkStatus.Offline, problem = "Pair it again")), loaded = false, projects = 0, anyThread = false)
        assertEquals(Triple("Environment unavailable", false, true), of(down))
        assertEquals("Pair it again", down.detail)
        assertEquals(Triple("Environments are off", false, true), of(homeEmpty(listOf(env(LinkStatus.Offline).copy(isOn = false)), loaded = false, projects = 0, anyThread = false)))
        assertEquals("The saved environment is offline. Check the URL or start the environment, then retry.", homeEmpty(listOf(env(LinkStatus.Offline)), false, 0, false).detail)
    }

    @Test
    fun `a machine that has spoken says what it holds`() {
        val online = listOf(env(LinkStatus.Online))
        assertEquals(Triple("No projects found", false, false), of(homeEmpty(online, loaded = true, projects = 0, anyThread = false)))
        assertEquals(Triple("No threads yet", false, false), of(homeEmpty(online, loaded = true, projects = 2, anyThread = false)))
        assertEquals(Triple("All settled", false, false), of(homeEmpty(online, loaded = true, projects = 2, anyThread = true)))
        assertEquals(Triple("No threads yet", false, true), of(homeEmpty(listOf(env(LinkStatus.Offline)), loaded = true, projects = 2, anyThread = false)), "cached rows, machine away")
    }
}
