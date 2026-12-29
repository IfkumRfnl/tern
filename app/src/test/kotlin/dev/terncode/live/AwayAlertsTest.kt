package dev.terncode.live

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowMarks
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.RowStatus
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.ThreadKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AwayAlertsTest {
    private val project = RowProject("m", "p", "pier", "P", 0)

    private fun row(id: String, status: RowStatusKind? = null, at: Long = 1, unread: Boolean = false, bySelf: Boolean = true, request: String? = null, syncing: Boolean = false) = InboxRow(
        ThreadKey("m", id), project, "Thread $id", RowPlace(if (status == RowStatusKind.Working) Bucket.Working else Bucket.Recent, at, unread = unread), RowTime(at), RowLine(LineKind.Plain),
        RowMarks(ProviderMark.Claude, canMarkUnread = bySelf), request?.let { RowRequest(it, RequestKind.Command) }, status?.let { RowStatus(it) }, syncing,
    )

    private fun AwayAlerts.told(vararg rows: InboxRow, live: Set<String> = setOf("m")) = look(rows.toList(), live).post.map { "${it.key.threadId} ${it.words} ${it.asks}" }

    @Test
    fun `a run that ends, fails or asks is told once, and each question by itself`() {
        val a = AwayAlerts()
        assertEquals(emptyList<String>(), a.told(row("1", RowStatusKind.Working), row("2", RowStatusKind.Approval, request = "r1"), row("3", RowStatusKind.Working)), "the first look")
        val next = arrayOf(row("1", at = 2, unread = true), row("2", RowStatusKind.Approval, at = 2, request = "r2"), row("3", RowStatusKind.Failed, at = 2))
        assertEquals(listOf("1 Done: pier false", "2 Approval: pier true", "3 Failed: pier true"), a.told(*next))
        assertEquals(emptyList<String>(), a.told(*next))
        assertEquals(listOf("1"), a.look(listOf(row("1", at = 2)), setOf("m")).over.map { it.threadId }, "read elsewhere")
    }

    @Test
    fun `what the user did, and what is old news, is not told`() {
        val a = AwayAlerts()
        a.told(row("stopped", RowStatusKind.Working), row("marked"), row("away", RowStatusKind.Working))
        assertEquals(emptyList<String>(), a.told(row("stopped", at = 2, unread = true, bySelf = false), row("marked", unread = true), row("away", RowStatusKind.Offline), row("away", at = 2, unread = true, syncing = true)))
        // Its machine is back and has checked in: now it holds.
        assertEquals(listOf("away Done: pier false"), a.told(row("away", at = 2, unread = true)))
        // The phone keeps some of the rows of a machine: the others are not new when it checks in, one that asks later is.
        val b = AwayAlerts()
        b.told(row("kept"), live = emptySet())
        assertEquals(emptyList<String>(), b.told(row("kept"), row("old", RowStatusKind.Input)))
        assertEquals(listOf("new Input: pier true"), b.told(row("kept"), row("old", RowStatusKind.Input), row("new", RowStatusKind.Input)))
    }
}
