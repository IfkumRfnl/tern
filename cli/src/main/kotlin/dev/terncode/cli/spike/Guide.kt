package dev.terncode.cli.spike

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One screen: what happens, what is contacted, and the work. [run] gets what it needs from the session. */
class Step(
    val id: String,
    val title: String,
    val lines: List<String>,
    /** Hosts in plain words; empty when nothing is contacted. */
    val contacts: List<String> = emptyList(),
    /** Work that must be possible even when an earlier step was blocked, such as cleaning up. Cannot be skipped, is never done. */
    val always: Boolean = false,
    /** For a step the next ones cannot do without: what to say when it was left, where the guide then stops. */
    val orStop: List<String> = emptyList(),
    val run: (Entry) -> Outcome,
)

/** Runs steps one screen at a time. Done steps are not repeated, so it resumes where it stopped. */
class Guide(private val session: SpikeSession, private val steps: List<Step>, private val stopOnBlock: Boolean, private val byHand: List<String>) {
    private val terminal = session.terminal
    private val state = session.state

    /** Returns true when the last step, which removes everything, ran to its end (by hand in part, if skipped). */
    fun all(): Boolean {
        steps.forEachIndexed { index, step ->
            if (done(step) || blocked() && !step.always) return@forEachIndexed
            val outcome = screen(step, "${index + 1} of ${steps.size}")
            if (step.orStop.isNotEmpty() && outcome != Outcome.PASSED && !blocked()) {
                step.orStop.forEach(terminal::show)
                throw StopRequested()
            }
            if (index == steps.lastIndex) return ended(step, outcome)
        }
        return false
    }

    /** A single sub-step, also when it was done before. */
    fun one(id: String): Boolean {
        val step = steps.first { it.id == id }
        return ended(step, screen(step, "single step"))
    }

    private fun done(step: Step) = when {
        step.always -> false
        step.orStop.isNotEmpty() -> state.outcomes[step.id] == Outcome.PASSED
        else -> state.outcomes[step.id] in DONE || step.id in state.left
    }

    private fun ended(step: Step, outcome: Outcome) = outcome == Outcome.PASSED || step.always && outcome == Outcome.SKIPPED

    private fun blocked() = stopOnBlock && Outcome.BLOCKED in state.outcomes.values

    private fun screen(step: Step, position: String): Outcome {
        show(step, position)
        agreeToFirstContact(step)
        while (true) {
            if (!goOn(step)) return state.outcomes[step.id]?.also { leave(step) } ?: session.record(step.id) { Outcome.SKIPPED }
            state.left.remove(step.id)
            val outcome = session.record(step.id, step.always, step.run)
            terminal.show()
            terminal.show("Result of \"${step.title}\": ${outcome.name.lowercase()}")
            if (session.stopNow) throw StopRequested()
            when (outcome) {
                Outcome.PASSED, Outcome.SKIPPED -> return outcome
                Outcome.BLOCKED -> {
                    if (stopOnBlock) terminal.show("The steps that need this are left out. Next: cleaning up.")
                    return outcome
                }
                Outcome.FAILED, Outcome.PENDING -> again(step)
            }
        }
    }

    private fun again(step: Step) {
        if (!step.always) return terminal.show("You can try this step again, or leave it as it is.")
        terminal.show("You can try this again now, or later. Nothing was deleted. If it does not work, end this by hand:")
        byHand.forEach { terminal.show("  $it") }
        terminal.show("and delete the files ${session.spike}.* in ${session.world.home}")
    }

    private fun goOn(step: Step): Boolean {
        if (step.always) return session.prompts.goOn("[Enter] go on   q stop:").isEmpty()
        return session.prompts.goOn("[Enter] go on   s skip   q stop:", "s").isEmpty()
    }

    /** Going on without it does not turn what was recorded into something else. */
    private fun leave(step: Step) {
        state.left.add(step.id)
        state.save()
    }

    private fun show(step: Step, position: String) {
        terminal.show("\n".repeat(2) + "=".repeat(78))
        terminal.show("${session.spike.uppercase()}  step $position:  ${step.title}")
        terminal.show("=".repeat(78))
        step.lines.forEach(terminal::show)
        terminal.show()
        if (step.contacts.isEmpty()) terminal.show("Contacts: this command contacts nothing in this step.")
        else step.contacts.forEach { terminal.show("Contacts: $it") }
        terminal.show()
    }

    private fun agreeToFirstContact(step: Step) {
        if (step.contacts.isEmpty() || "contact" in state.agreed) return
        terminal.show("This is the first time this spike sends anything. It only goes to the address above.")
        session.prompts.agree("Type yes to allow it, q to stop:", "yes")
        state.agreed.add("contact")
        state.save()
    }

    private companion object { val DONE = setOf(Outcome.PASSED, Outcome.SKIPPED, Outcome.BLOCKED) }
}

/** Waits for a re-check in this window. The time is on disk: closing the window or restarting the PC loses nothing. */
class Waiter(private val session: SpikeSession) {
    fun until(name: String, what: String) {
        if (name !in session.state.due) return
        val now = session.world.now
        var told = Long.MAX_VALUE
        while (true) {
            val due = session.state.due[name] ?: throw StopRequested()
            val left = due - now()
            if (left <= 0) break
            if (told == Long.MAX_VALUE) announce(due, what)
            val minutes = (left + 59_999) / 60_000
            if (minutes <= told - 10) {
                session.terminal.show("  $minutes minutes left")
                told = minutes
            }
            session.world.sleep(minOf(left, 20_000))
            if (due <= now()) session.reload()
        }
        session.bell()
        session.terminal.show("It is time: $what.")
    }

    private fun announce(due: Long, what: String) {
        val at = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(due))
        session.terminal.show("$what is due at $at. Leave this window open, or close it and run the same command again later.")
    }
}
