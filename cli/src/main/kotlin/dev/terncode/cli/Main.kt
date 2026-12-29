package dev.terncode.cli

import dev.terncode.cli.spike.SpikeCommand
import dev.terncode.cli.spike.SpikeRunner
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

/** One subcommand. `measure` will add its own to [COMMANDS]. */
interface Command {
    val name: String
    val usage: String
    suspend fun run(context: Context, args: Args): Int
}

/** Positional arguments and `--key value` or `--flag` options. */
class Args(val raw: List<String>, private val switches: Set<String> = setOf("no-deflate", "no-parts")) {
    val positional = ArrayList<String>()
    private val options = HashMap<String, String>()

    init {
        var i = 0
        while (i < raw.size) {
            val a = raw[i++]
            if (!a.startsWith("--")) { positional.add(a); continue }
            val key = a.removePrefix("--")
            options[key] = if (key in switches || i >= raw.size) "true" else raw[i++]
        }
    }

    fun option(key: String): String? = options[key]
    fun flag(key: String) = options[key] == "true"
    fun at(index: Int, what: String): String = positional.getOrNull(index) ?: throw UsageException("missing $what")
}

class UsageException(message: String) : RuntimeException(message)

private val COMMANDS: List<Command> = listOf(PairCommand, ListCommand, TailCommand, SendCommand, RecordCommand, ProbeCommand, GenerateCommand, DecodeCommand,
    SpikeCommand("s2"), SpikeCommand("s3"), SpikeCommand("status"))

private fun projectRoot(): Path {
    var dir: Path? = Path.of("").toAbsolutePath()
    while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
    return checkNotNull(dir) { "run inside the project" }
}

private fun spike(command: SpikeCommand, words: List<String>): Int = try {
    command.start(projectRoot(), words)
} catch (e: Throwable) {
    System.err.println("stopped (${e.javaClass.simpleName})")
    1
}

fun main(raw: Array<String>) {
    val command = COMMANDS.firstOrNull { it.name == raw.firstOrNull() }
    if (command == null) {
        println(COMMANDS.joinToString("\n", "usage:\n") { "  tern ${it.name} ${it.usage}" })
        if (raw.any { "://" in it || "token=" in it }) SpikeRunner.HISTORY.forEach(::println)
        exitProcess(64)
    }
    // Before any argument is taken apart or repeated in a message.
    if (command is SpikeCommand) exitProcess(spike(command, raw.drop(1)))
    val args = Args(raw.drop(1))
    val context = Context(projectRoot(), args.option("base") ?: "http://127.0.0.1:4783")
    val code = try {
        runBlocking { command.run(context, args) }
    } catch (e: UsageException) {
        System.err.println("${e.message}\n  tern ${command.name} ${command.usage}")
        64
    } catch (e: Exception) {
        System.err.println("${e.javaClass.simpleName}: ${e.message}")
        1
    }
    context.environment.http.shutdown()
    exitProcess(code)
}
