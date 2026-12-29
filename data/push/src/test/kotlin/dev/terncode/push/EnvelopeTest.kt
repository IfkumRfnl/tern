package dev.terncode.push

import dev.terncode.push.PushRejected.Reason
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EnvelopeTest {
    private val key = PushEnvelope.eventKey("env", "thread", PushKind.APPROVAL, "req-1")
    private val full = PushEnvelope(key, "env", "thread", PushKind.APPROVAL, 1_790_000_000_000, "Title", "rm -r build", true)

    @Test fun `round trip`() {
        assertEquals(full, PushEnvelope.parse(full.encode()))
        val bare = PushEnvelope(key, "env", "thread", PushKind.COMPLETED, 5)
        assertEquals(bare, PushEnvelope.parse(bare.encode()))
        assertFalse(bare.encode().decodeToString().contains("title"))
    }

    @Test fun `wire form`() = assertEquals(
        """{"v":1,"key":"$key","env":"env","thread":"thread","kind":"approval","at":1790000000000,"title":"Title","detail":"rm -r build","whole":true}""",
        full.encode().decodeToString(),
    )

    @Test fun `event keys`() {
        assertEquals(22, key.length)
        assertEquals(key, PushEnvelope.eventKey("env", "thread", PushKind.APPROVAL, "req-1"), "two bridges agree")
        val others = listOf(
            PushEnvelope.eventKey("envt", "hread", PushKind.APPROVAL, "req-1"),
            PushEnvelope.eventKey("env", "thread", PushKind.QUESTION, "req-1"),
            PushEnvelope.eventKey("env", "thread", PushKind.APPROVAL, "req-2"),
            PushEnvelope.eventKey("env", "threa", PushKind.APPROVAL, "dreq-1"),
        )
        others.forEach { assertNotEquals(key, it) }
        assertEquals(4, others.toSet().size)
    }

    @Test fun `unknown kinds and fields are tolerated, a command is whole only if it says so`() {
        val text = """{"v":1,"key":"k","env":"e","thread":"t","kind":"dance","at":3,"detail":"x","new":{"a":1}}"""
        val p = PushEnvelope.parse(text.encodeToByteArray())
        assertEquals(PushKind.UNKNOWN, p.kind)
        assertFalse(p.whole)
        assertNull(p.title)
    }

    @Test fun `later versions and junk are refused`() {
        fun reason(s: String) = rejection { PushEnvelope.parse(s.encodeToByteArray()) }
        assertEquals(Reason.VERSION, reason("""{"v":2,"key":"k","env":"e","thread":"t","kind":"approval","at":3}"""))
        assertEquals(Reason.VERSION, reason("""{"v":2,"anything":true}"""))
        val emptyKey = """{"v":1,"key":"","env":"e","thread":"t","kind":"approval","at":3}"""
        for (s in listOf("", "null", "[]", "{}", "{\"v\":1}", "{\"v\":\"x\"}", "{\"v\":1,\"key\":5", "\u0000", emptyKey)) {
            assertEquals(Reason.ENVELOPE, reason(s), s)
        }
        assertEquals(Reason.ENVELOPE, reason("[".repeat(3900)))
        assertEquals(Reason.ENVELOPE, rejection { PushEnvelope.parse(byteArrayOf(-1, -2)) })
    }

    @Test fun `a detail that does not fit is cut and no longer whole`() {
        val long = "😀é\"\n".repeat(3000)
        val fitted = full.copy(detail = long).fit()
        val detail = fitted.detail!!
        assertFalse(fitted.whole)
        assertTrue(fitted.encode().size in 3900..3993, "${fitted.encode().size}")
        assertTrue(detail.isNotEmpty() && long.startsWith(detail))
        assertFalse(detail.last().isHighSurrogate())
        assertEquals(fitted, PushEnvelope.parse(fitted.encode()))
    }

    @Test fun `an envelope that fits is left alone`() = assertEquals(full, full.fit())

    @Test fun `a title that does not fit is cut too`() {
        val fitted = full.copy(title = "t".repeat(9000), detail = "d".repeat(9000)).fit()
        assertTrue(fitted.encode().size <= 3993)
        assertEquals("", fitted.detail)
        assertFalse(fitted.whole)
        assertTrue(fitted.title!!.length > 3000)
    }

    @Test fun `ids that cannot fit are refused, not cut`() =
        assertEquals(Reason.SIZE, rejection { full.copy(thread = "t".repeat(4000)).fit() })
}
