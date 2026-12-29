package dev.terncode.cli.spike

import dev.terncode.cli.Args
import dev.terncode.cli.Command
import dev.terncode.cli.Context
import dev.terncode.connect.ConnectConfig
import dev.terncode.connect.Secret
import java.nio.file.Files
import java.nio.file.Path

/**
 * `tern s2` and `tern s3`. Run by the user in their own terminal; without a console they refuse. `status` asks nothing
 * and so needs no console; as a command of its own it reports both.
 */
class SpikeCommand(override val name: String) : Command {
    override val usage = when (name) {
        "s2" -> "[pair|routes|tunnel|recheck|revoke|clean|status]    guided; codes are typed, never arguments"
        "s3" -> "[methods|login|token|machines|exchange|connect [n]|logout|status]    guided; codes are typed, never arguments"
        else -> "  where s2 and s3 are; changes nothing"
    }

    override suspend fun run(context: Context, args: Args): Int = start(context.root, args.raw)

    /** [words] as they were typed: options are not taken apart before they are refused. */
    fun start(root: Path, words: List<String>): Int {
        val reports = if (name == "status") words.isEmpty() else words == listOf("status")
        val terminal = ConsoleTerminal.attached() ?: Printer.takeIf { reports }
        if (terminal == null) {
            System.err.println("tern $name is for a person in their own terminal window. There is no console here, so it does nothing.")
            return 77
        }
        val local = System.getenv("LOCALAPPDATA")?.let(Path::of)
        if (local == null || !local.isAbsolute || !Files.isDirectory(local) || local.startsWith(root)) {
            terminal.show("LOCALAPPDATA is not set to a folder outside the project. Stopped.")
            return 1
        }
        val world = SpikeWorld(terminal, ConnectConfig.packaged(), local.resolve("TernCode").resolve("spike"), root.resolve("evidence"))
        if (name != "status") return SpikeRunner(world, name).run(words)
        if (reports) return listOf("s2", "s3").maxOf { spike ->
            terminal.show("${spike.uppercase()}:")
            SpikeStatus(world, spike).report()
        }
        terminal.show("tern status takes nothing more, so nothing was done.")
        SpikeRunner.HISTORY.forEach(terminal::show)
        return 64
    }

    private object Printer : Terminal {
        override fun show(text: String) = println(text)
        override fun ask(prompt: String): String = throw StopRequested()
        override fun secret(prompt: String): Secret? = throw StopRequested()
    }
}

/** Says where a spike is. Reads its progress file and nothing else; writes, locks, asks and contacts nothing. */
class SpikeStatus(private val world: SpikeWorld, private val spike: String) {
    private val screen = world.terminal

    fun report(): Int {
        val state = try {
            SpikeState(world.home.resolve("$spike.state.json"), world.home.resolve("$spike.state.tmp"), world.now)
        } catch (_: VaultUnreadable) {
            screen.show("  What is stored cannot be read now. Run \"tern $spike\" to see what can be done.")
            return 1
        }
        if (state.isNew) screen.show("  Not started, nothing stored.")
        state.outcomes.forEach { (step, outcome) -> screen.show("  $step: ${outcome.name.lowercase()}") }
        state.due.forEach { (what, at) -> screen.show("  $what due in ${minutes(at)} minutes") }
        state.hold.filterValues { it > world.now() }.forEach { (what, at) -> screen.show("  ${named(what)}: asked to wait ${minutes(at)} more minutes") }
        return 0
    }

    private fun minutes(at: Long) = maxOf(0, (at - world.now() + 59_999) / 60_000)

    private fun named(hold: String) = when (hold) {
        SpikeSession.LOGIN -> "sign-in"
        SpikeState.holdKey(world.config.clerkUrl) -> "clerk"
        SpikeState.holdKey(world.config.relayUrl) -> "relay"
        else -> "a machine"
    }
}

class SpikeRunner(private val world: SpikeWorld, private val spike: String) {
    private val terminal = world.terminal
    private val ids = if (spike == "s2") S2Spike.IDS else S3Spike.IDS
    private val last = ids.last()

    /** Taken up front: it must be there when something else is not. */
    private val byHand = if (spike == "s2") S2Spike.BY_HAND else S3Spike.BY_HAND

    /** Never throws and never prints an exception's text or an argument. */
    fun run(words: List<String>): Int {
        if (!acceptable(words)) return refused()
        if (words == listOf("status")) return SpikeStatus(world, spike).report()
        val lock = try {
            SpikeLock.take(world.home, spike) ?: return busy()
        } catch (e: Exception) {
            terminal.show("${world.home} cannot be used (${e.javaClass.simpleName}). Nothing was done.")
            return 1
        }
        try {
            return locked(words)
        } finally {
            lock.close()
        }
    }

    private fun locked(words: List<String>): Int {
        // S2 pairs with a server on this PC; S3 has nothing to do with loopback unless its hosts are fakes there.
        val session = try {
            SpikeSession(world, spike, loopbackAllowed = spike == "s2" || world.config.isLoopback)
        } catch (_: VaultUnreadable) {
            return unreadable()
        }
        return try {
            dispatch(session, words)
        } catch (_: StopRequested) {
            stopped(session)
        } catch (_: VaultUnreadable) {
            unreadable()
        } catch (e: Throwable) {
            terminal.show("Stopped by an internal problem (${e.javaClass.simpleName}). What is stored stays; \"tern $spike $last\" removes it.")
            terminal.show("If that does not work either, end this by hand:")
            byHand.forEach { terminal.show("  - $it") }
            1
        } finally {
            session.close()
        }
    }

    private fun acceptable(words: List<String>) = when (words.size) {
        0 -> true
        1 -> words[0] in ids || words[0] == "status"
        2 -> spike == "s3" && words[0] == "connect" && words[1].matches(Regex("[1-9][0-9]?"))
        else -> false
    }

    private fun refused(): Int {
        terminal.show("Not a step of this command, so nothing was done. Links, codes, passwords and options are never arguments.")
        HISTORY.forEach(terminal::show)
        terminal.show("Steps: ${ids.joinToString()}, status.  Run \"tern $spike\" for all of them; it asks for what it needs.")
        return 64
    }

    private fun busy(): Int {
        terminal.show("Another window is running \"tern $spike\" (perhaps it is waiting). Go on there, or close it first. Nothing was done.")
        return 1
    }

    private fun dispatch(session: SpikeSession, words: List<String>): Int {
        val id = words.firstOrNull()
        val steps = if (spike == "s2") S2Spike(session).steps else S3Spike(session, words.getOrNull(1)?.toInt()).steps
        if (id == null) welcome(session)
        val guide = Guide(session, steps, stopOnBlock = spike == "s3", byHand)
        val finished = if (id == null) guide.all() else guide.one(id)
        if (finished && (id == null || id == last)) return finish(session)
        session.terminal.show("Result file: ${session.resultPath}")
        return if (finished) 0 else 1
    }

    private fun welcome(session: SpikeSession) {
        val screen = session.terminal
        screen.show("Tern Code, spike ${spike.uppercase()}. Unofficial client for T3 Code; not made by T3 Tools.")
        screen.show("One screen per step. At each question: Enter or y goes on, s skips a step where it is offered, q stops.")
        screen.show("Anything else is asked again. After q or Ctrl+C run the same command later; it goes on where it stopped.")
        screen.show("Saved on this PC, encrypted for your Windows user: ${world.home}")
        screen.show("Result file, hashes and numbers only: ${session.resultPath}")
        if (!session.state.isNew) screen.show("Going on where you stopped. Done: ${session.state.outcomes.filterValues { it == Outcome.PASSED }.keys.joinToString().ifEmpty { "nothing yet" }}")
    }

    private fun finish(session: SpikeSession): Int = removed(session.wipe()).also { session.terminal.show("Result file: ${session.resultPath}") }

    private fun removed(left: List<Path>): Int {
        if (left.isEmpty()) terminal.show("Removed: everything this spike (${spike.uppercase()}) stored in ${world.home}.")
        else left.forEach { terminal.show("Could not be removed, please delete it: $it") }
        return if (left.isEmpty()) 0 else 1
    }

    private fun stopped(session: SpikeSession): Int {
        session.terminal.show()
        session.terminal.show("Stopped. Run \"tern $spike\" to go on.")
        if (session.vault.exists) session.terminal.show("The spike's key and sign-in or pairing stay on this PC, encrypted, until \"tern $spike $last\".")
        return 75
    }

    /** Only this spike's files; what they were the key to is named first. */
    private fun unreadable(): Int {
        terminal.show("What this spike (${spike.uppercase()}) stored cannot be read: another Windows user, a damaged file, or Windows' data protection did not answer.")
        terminal.show("Try again first. If that does not help, these may still be valid and have to be ended by hand:")
        byHand.forEach { terminal.show("  - $it") }
        val answer = try {
            Prompts(terminal).choice("Type delete to remove this spike's files from this PC, Enter to leave them:", "delete", "")
        } catch (_: StopRequested) { "" }
        return if (answer == "delete") removed(SpikeFiles.destroy(world.home, spike)) else 1
    }

    companion object {
        val HISTORY = listOf(
            "What you typed is now in this window's history, and PowerShell keeps it in a file. If it held a link, code or password,",
            "make a new one, and delete the line from the file that  (Get-PSReadLineOption).HistorySavePath  names.",
        )
    }
}
