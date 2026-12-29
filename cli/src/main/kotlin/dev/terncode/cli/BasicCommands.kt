package dev.terncode.cli

import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject

object PairCommand : Command {
    override val name = "pair"
    override val usage = "<token>    (a token from `sandbox.ps1 pair`; or - to read it from stdin)"
    override suspend fun run(context: Context, args: Args): Int {
        val token = args.at(0, "token").let { if (it == "-") readln().trim() else it }
        val descriptor = context.environment.descriptor()
        check(descriptor["orchestrationProtocolVersion"].toString() == PROTOCOL) { "protocol ${descriptor["orchestrationProtocolVersion"]}" }
        println("paired with ${descriptor.text("label")} ${descriptor.text("serverVersion")}: ${context.environment.pair(token)}")
        return 0
    }
}

object ListCommand : Command {
    override val name = "list"
    override val usage = ""
    override suspend fun run(context: Context, args: Args): Int {
        val socket = context.connect()
        val shell = socket.shellSnapshot()
        for (p in shell.getValue("projects") as JsonArray) println("project ${p.jsonObject.text("id")} ${p.jsonObject.text("title")}")
        for (t in shell.getValue("threads") as JsonArray) t.jsonObject.run { println("thread ${text("id")} ${text("status")} ${text("title")}") }
        socket.close()
        return 0
    }
}

object TailCommand : Command {
    override val name = "tail"
    override val usage = "<threadId> [--seconds 60]"
    override suspend fun run(context: Context, args: Args): Int {
        val socket = context.connect()
        socket.call(Payloads.THREAD, Payloads.thread(args.at(0, "threadId"))) { text ->
            val item = Json.parseToJsonElement(text).jsonObject
            val event = item["event"]?.jsonObject
            println("${item.text("kind")} ${item.text("sequence") ?: item.text("snapshotSequence") ?: ""} ${event?.text("type").orEmpty()} ${utf8Size(text)} B")
        }
        delay((args.option("seconds")?.toLong() ?: 60) * 1000)
        socket.close()
        return 0
    }
}

object SendCommand : Command {
    override val name = "send"
    override val usage = "<threadId> <text>"
    override suspend fun run(context: Context, args: Args): Int {
        val socket = context.connect()
        println("sequence ${socket.dispatch(Payloads.send(args.at(0, "threadId"), args.at(1, "text")))}")
        socket.close()
        return 0
    }
}
