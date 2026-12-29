package dev.terncode.testing.net

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** A socket to a server that negotiated `permessage-deflate` (without context takeover) and can write any bytes. */
interface FrameLimitUnderTest : AutoCloseable {
    /** Bytes a message may have after inflating. A test may set a small one. */
    val limit: Int

    /** Whether the limit holds before anything is inflated (or while). If not, [documentation] says what that costs. */
    val limitsBeforeInflating: Boolean

    /** The file that says so, for people: data/net/THREATS.md. */
    fun documentation(): String

    fun send(bytes: ByteArray)

    /** Waits until what was sent has arrived or the socket has ended. The lengths of the messages that were taken. */
    fun received(): List<Int>

    fun isEnded(): Boolean

    /** The most bytes that were held for one message, if it can be told. */
    fun mostHeld(): Long?
}

fun interface FrameLimitFactory {
    fun open(): FrameLimitUnderTest
}

/** What a server writes: RFC 6455 frames, RFC 7692 compression. */
object WireFrames {
    /** A frame of T3's that nobody knows, [length] characters long. */
    fun message(length: Int): String = """{"_tag":"Pad","pad":"""".let { it + "x".repeat(length - it.length - 2) + "\"}" }

    fun text(payload: ByteArray, isFirst: Boolean = true, isLast: Boolean = true, isCompressed: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (isLast) 0x80 else 0) or (if (isCompressed && isFirst) 0x40 else 0) or if (isFirst) 1 else 0)
        when {
            payload.size < 126 -> out.write(payload.size)
            payload.size < 65_536 -> { out.write(126); out.write(payload.size shr 8); out.write(payload.size) }
            else -> { out.write(127); for (shift in 56 downTo 0 step 8) out.write((payload.size.toLong() shr shift).toInt()) }
        }
        out.write(payload)
        return out.toByteArray()
    }

    fun compressed(text: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        deflater.setInput(text)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        while (true) {
            val count = deflater.deflate(buffer, 0, buffer.size, Deflater.SYNC_FLUSH)
            out.write(buffer, 0, count)
            if (count < buffer.size) break
        }
        deflater.end()
        return out.toByteArray().dropLast(4).toByteArray()
    }
}

/** Decision 011.12: a frame limit before inflating where OkHttp allows it, else documented. For a subclass in data/net. */
@Timeout(60)
abstract class FrameLimitSuite(private val factory: FrameLimitFactory) {
    private fun socket(test: (FrameLimitUnderTest) -> Unit) = factory.open().use(test)

    private fun FrameLimitUnderTest.assertRefused(where: String) {
        assertEquals(emptyList<Int>(), received(), where)
        assertTrue(isEnded(), "$where: the socket goes on")
    }

    @Test
    fun `the limit is one`() = socket { socket -> assertTrue(socket.limit in 1..64 * 1024 * 1024, "${socket.limit}") }

    @Test
    fun `a message up to the limit is taken, compressed or not, whole or in pieces`() = socket { socket ->
        val length = socket.limit - 16
        val text = WireFrames.message(length).toByteArray()
        socket.send(WireFrames.text(text))
        socket.send(WireFrames.text(WireFrames.compressed(text), isCompressed = true))
        val half = length / 2
        socket.send(WireFrames.text(text.copyOfRange(0, half), isLast = false) + WireFrames.text(text.copyOfRange(half, length), isFirst = false))
        assertEquals(listOf(length, length, length), socket.received())
        assertTrue(!socket.isEnded())
    }

    @Test
    fun `a longer one ends the socket and is not handed on`() = socket { socket ->
        socket.send(WireFrames.text(WireFrames.message(socket.limit + 1).toByteArray()))
        socket.assertRefused("in one frame")
    }

    @Test
    fun `also in pieces that are each short enough`() = socket { socket ->
        val text = WireFrames.message(socket.limit + 10).toByteArray()
        val third = text.size / 3
        val first = WireFrames.text(text.copyOfRange(0, third), isLast = false)
        val second = WireFrames.text(text.copyOfRange(third, 2 * third), isFirst = false, isLast = false)
        socket.send(first + second + WireFrames.text(text.copyOfRange(2 * third, text.size), isFirst = false))
        socket.assertRefused("in three frames")
    }

    /** T3's own parts (`frameParts`): a frame that begins with a record separator is continued by the next. */
    @Test
    fun `also in parts of T3's`() = socket { socket ->
        val text = WireFrames.message(socket.limit + 10)
        val third = text.length / 3
        val parts = listOf("\u001e" + text.take(third), "\u001e" + text.substring(third, 2 * third), text.substring(2 * third))
        socket.send(parts.map { WireFrames.text(it.toByteArray()) }.reduce(ByteArray::plus))
        socket.assertRefused("in three parts")
    }

    @Test
    fun `also when it is small on the wire`() = socket { socket ->
        val bytes = WireFrames.compressed(WireFrames.message(socket.limit * 8).toByteArray())
        assertTrue(bytes.size < socket.limit, "${bytes.size} bytes on the wire")
        socket.send(WireFrames.text(bytes, isCompressed = true))
        socket.assertRefused("compressed")
        if (socket.limitsBeforeInflating) socket.mostHeld()?.let { assertTrue(it <= 2L * socket.limit, "$it bytes were held for a limit of ${socket.limit}") }
    }

    @Test
    fun `where it cannot be limited before inflating that is written down`() = socket { socket ->
        if (socket.limitsBeforeInflating) return@socket
        val text = socket.documentation()
        assertTrue(text.contains("inflat", ignoreCase = true) && text.contains("limit", ignoreCase = true), "nothing about a limit and inflating")
    }

    @Test
    fun `many messages below the limit are not one above it`() = socket { socket ->
        val length = socket.limit / 2
        repeat(6) { socket.send(WireFrames.text(WireFrames.message(length).toByteArray())) }
        assertEquals(List(6) { length }, socket.received())
        assertTrue(!socket.isEnded())
    }
}

/** Looking items up over a socket (`orchestration.getTurnItem`). Time stands still but in [timeOut]. */
interface ItemLookUpsUnderTest : AutoCloseable {
    fun ask(itemId: String, done: (String?) -> Unit)

    /** Longer than an answer is waited for. */
    fun timeOut()

    /** The server answers what was asked about [itemId], perhaps late. */
    fun answer(itemId: String)

    /** How many requests the socket still has in its map, of any kind. */
    fun waiting(): Int

    /** What was sent and answered has arrived. */
    fun settle()
}

fun interface ItemLookUpsFactory {
    fun open(): ItemLookUpsUnderTest
}

/** Decision 011.14: timed-out item look-ups leave the map. For a subclass in data/net. */
@Timeout(60)
abstract class ItemLookUpSuite(private val factory: ItemLookUpsFactory) {
    private class Answers { val all = java.util.Collections.synchronizedList(ArrayList<String?>()) }

    private fun items(test: (ItemLookUpsUnderTest) -> Unit) = factory.open().use(test)

    private fun ItemLookUpsUnderTest.ask(itemId: String): Answers = Answers().also { answers -> ask(itemId) { answers.all += it } }

    @Test
    fun `one that is answered leaves the map`() = items { items ->
        val before = items.waiting()
        val answers = items.ask("item-1")
        items.settle()
        assertEquals(before + 1, items.waiting())
        items.answer("item-1")
        items.settle()
        assertEquals(listOf<String?>("item-1"), answers.all)
        assertEquals(before, items.waiting())
    }

    @Test
    fun `one that times out leaves the map, and is answered once with nothing`() = items { items ->
        val before = items.waiting()
        val answers = items.ask("item-1")
        items.settle()
        items.timeOut()
        items.settle()
        assertEquals(listOf<String?>(null), answers.all)
        assertEquals(before, items.waiting())
        items.answer("item-1")
        items.timeOut()
        items.settle()
        assertEquals(listOf<String?>(null), answers.all, "a late answer")
        assertEquals(before, items.waiting())
    }

    @Test
    fun `many that time out leave nothing behind`() = items { items ->
        val before = items.waiting()
        repeat(5) { round ->
            val all = (1..40).map { items.ask("item-$round-$it") }
            items.settle()
            items.timeOut()
            items.settle()
            assertTrue(all.all { it.all == listOf<String?>(null) })
            assertEquals(before, items.waiting(), "round $round")
        }
    }

    @Test
    fun `one that times out takes no other with it`() = items { items ->
        val first = items.ask("item-1")
        items.settle()
        items.timeOut()
        val second = items.ask("item-2")
        items.settle()
        items.answer("item-1")
        items.answer("item-2")
        items.settle()
        assertEquals(listOf<String?>(null), first.all)
        assertEquals(listOf<String?>("item-2"), second.all)
    }
}
