package dev.terncode.push.spike

import dev.terncode.push.PushAddress
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.writeText
import kotlin.system.exitProcess

/**
 * Called by scripts\push-spike.ps1. The phone's line comes on standard input, never as an argument.
 *   check                                              prints host and fingerprint
 *   send <part> <runDir> <run> <ledger> <consent> [cap]
 *   report <runDir>
 */
fun main(args: Array<String>) {
    exitProcess(
        when (args.firstOrNull()) {
            "check" -> check()
            "send" -> send(args.drop(1))
            "report" -> report(Path(args[1]))
            else -> Exit.USAGE
        },
    )
}

object Exit {
    const val USAGE = 2
    const val BAD_LINE = 3
    const val NO_CONSENT = 10
    const val CAP = 11
    const val STOPPED = 12
    const val REFUSED = 13
}

private fun address(): PushAddress? = PushAddress.parse(readlnOrNull().orEmpty())

private fun check(): Int {
    val address = address() ?: return Exit.BAD_LINE
    println(address.host)
    println(address.fingerprint)
    return 0
}

private fun send(args: List<String>): Int {
    val part = Part.of(args[0]) ?: return Exit.USAGE
    val address = address() ?: return Exit.BAD_LINE
    if (!Consent.given(Path(args[4]), address)) return Exit.NO_CONSENT
    val cap = args.getOrNull(5)?.toInt() ?: Ledger.MAX_PER_DAY
    val log = RunLog(Path(args[1]).resolve("sends.jsonl"))
    return try {
        Ledger.open(Path(args[3]), Time.System, cap).use { ledger ->
            val http = HttpTransport()
            when (Sender(address, args[2], log, ledger, Time.System, http::send, ::println).run(part)) {
                Outcome.DONE -> 0
                Outcome.CAP -> Exit.CAP
                Outcome.STOPPED -> Exit.STOPPED
            }
        }
    } catch (e: IllegalStateException) {
        println(e.message)
        Exit.REFUSED
    } catch (e: IllegalArgumentException) {
        println(e.message)
        Exit.REFUSED
    }
}

private fun report(dir: Path): Int {
    val text = Report.of(dir).markdown()
    dir.resolve("report.md").writeText(text)
    println(text)
    return 0
}
