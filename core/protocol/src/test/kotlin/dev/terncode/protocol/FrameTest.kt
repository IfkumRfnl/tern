package dev.terncode.protocol

import dev.terncode.protocol.frame.Envelope
import dev.terncode.protocol.frame.FrameJoiner
import dev.terncode.protocol.frame.ServerFrame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FrameTest {
    @Test
    fun `every recorded server frame has the tag, request id and values a JSON tree sees`() {
        var frames = 0
        val paths = Fixtures.sessions().map { "sessions/$it.jsonl" } + listOf("frames/exits.jsonl", "frames/noack.jsonl")
        for (path in paths) for (e in Fixtures.entries(path)) {
            if (!e.incoming) continue
            val read = ArrayList<ServerFrame>()
            Envelope.read(checkNotNull(e.text)) { read += it }
            val trees = Fixtures.frames(e.text!!)
            assertEquals(trees.size, read.size)
            trees.zip(read).forEach { (tree, frame) -> check(frame, tree) }
            frames += read.size
        }
        assertTrue(frames > 300) { "only $frames frames" }
    }

    /** What T3 servers since #69969 do with those that wait for one another. */
    @Test
    fun `frames in an array are read like single ones, in their order`() {
        val texts = Fixtures.sessions().flatMap { Fixtures.entries("sessions/$it.jsonl") }.filter { it.incoming }.mapNotNull { it.text }.filter { it.startsWith("{") }.take(60)
        val frames = ArrayList<ServerFrame>()
        Envelope.read(texts.joinToString(",", "[", "]")) { frames += it }
        assertEquals(texts.size, frames.size)
        texts.zip(frames).forEach { (text, frame) -> check(frame, Json.parseToJsonElement(text).jsonObject) }
    }

    private fun check(frame: ServerFrame, tree: JsonObject) = when (tree.str("_tag")) {
        "Chunk" -> {
            frame as ServerFrame.Chunk
            assertEquals(tree.str("requestId"), frame.requestId)
            val values = tree.getValue("values").jsonArray
            assertEquals(values.toList(), frame.values.indices.map { Json.parseToJsonElement(frame.value(it)) })
        }
        "Exit" -> {
            frame as ServerFrame.Exit
            val exit = tree.getValue("exit").jsonObject
            assertEquals(tree.str("requestId"), frame.requestId)
            assertEquals(exit.str("_tag"), frame.exitTag)
            assertEquals(exit["value"], frame.value?.let(Json::parseToJsonElement))
            assertEquals(exit["cause"]?.jsonArray?.map { it.jsonObject.str("_tag") }.orEmpty(), frame.causeTags)
        }
        "Defect" -> assertTrue(frame is ServerFrame.Defect)
        "Pong" -> assertEquals(ServerFrame.Pong, frame)
        else -> throw AssertionError("unexpected tag in a recording: $tree")
    }

    @Test
    fun `the recorded exits are told apart`() {
        val exits = Fixtures.entries("frames/exits.jsonl").filter { it.incoming }.mapNotNull { Envelope.parse(it.text!!) as? ServerFrame.Exit }
        // The order of the probe's requests: ok, unknown thread, refused command, bad payload, unknown command type,
        // interrupted stream, unknown thread stream, unknown method, ok.
        val expected = listOf("", "Fail", "Fail", "Die", "Die", "Interrupt", "Fail", "Die", "")
        assertEquals(expected, exits.map { it.causeTags.joinToString() })
    }

    @Test
    fun `parts at the recorded sizes join to the recorded frame`() {
        var split = 0
        for (session in Fixtures.sessions()) for (e in Fixtures.entries("sessions/$session.jsonl")) {
            if (e.parts == null) continue
            val whole = checkNotNull(e.text)
            val joiner = FrameJoiner()
            val pieces = whole.chunked(10_000)
            for (piece in pieces.dropLast(1)) assertNull(joiner.accept(FrameJoiner.PART_PREFIX + piece))
            assertEquals(whole, joiner.accept(pieces.last()))
            // Nothing is left over for the next frame.
            assertEquals("""{"_tag":"Pong"}""", joiner.accept("""{"_tag":"Pong"}"""))
            split++
        }
        assertTrue(split > 0) { "no recorded frame was split" }
    }

    @Test
    fun `T3 limits every part to 48 KiB`() {
        val parts = Fixtures.sessions().flatMap { Fixtures.entries("sessions/$it.jsonl") }.mapNotNull { it.parts }
        assertTrue(parts.all { p -> p.dropLast(1).all { it in 49_100..49_152 } && p.last() <= 49_152 }) { parts.toString() }
    }
}
