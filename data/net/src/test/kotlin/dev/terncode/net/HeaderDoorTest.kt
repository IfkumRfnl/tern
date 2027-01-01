package dev.terncode.net

import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.SocketTicket
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A socket let in by its headers, and what happens where they do not work. */
class HeaderDoorTest {
    private val tickets = "/api/auth/websocket-ticket/rpc"

    @Test
    fun `the token and a proof go with the upgrade, and no ticket is asked for`() = LinkRig().use { rig ->
        val socket = rig.open()
        assertEquals(listOf("opened"), rig.events)
        assertEquals(0, rig.machine.count(tickets))
        val upgrade = rig.machine.asked.single { it.path == "/ws" }
        assertEquals("DPoP token-1", upgrade.headers["authorization"])
        assertTrue(FakeMachine.signedBy(upgrade) != null)
        assertEquals(listOf("GET", "${rig.machine.base}ws"), listOf("htm", "htu").map { upgrade.proof!!.text(it) })
        assertEquals(setOf("clientSurface", "clientAppVersion", "clientDeviceType", "clientOs", "orchestrationProtocol", "clientCapabilities", "frameParts"), upgrade.query.keys, "nothing secret in the address")
        assertTrue(rig.link.http.serverMillis()!! in System.currentTimeMillis() - 340_000..System.currentTimeMillis() - 320_000, "the proof says what time it is there")
        rig.peer().drop()
        rig.until("lost") { "closed" in rig.events }
        rig.on { socket.close() }
    }

    @Test
    fun `where they are refused a ticket is used, and for a while at once`() = LinkRig().use { rig ->
        rig.machine.refuseSocket = 401
        repeat(2) { rig.ticket() }
        assertEquals(1, rig.machine.count("/ws"))
        assertEquals(2, rig.machine.count(tickets))
        rig.machine.refuseSocket = null
        rig.open()
        assertEquals("opened", rig.events.last())
        assertTrue("wsTicket" in rig.machine.asked.last { it.path == "/ws" }.query)
    }

    @Test
    fun `one that nobody takes is closed, and one that was taken is not`() = LinkRig().use { rig ->
        val answer = arrayOfNulls<LinkAnswer<SocketTicket>>(1)
        val asked = rig.on { rig.link.authorize(rig.route) { answer[0] = it } }
        rig.until("an answer") { rig.on { answer[0] } != null }
        assertFalse(rig.peer().isClosed)
        rig.on { asked.cancel() }
        rig.until("closed") { rig.machine.peers.single().isClosed }
        rig.ticket().discard()
        rig.until("closed too") { rig.machine.peers.size == 2 && rig.machine.peers.all { it.isClosed } }
    }
}
