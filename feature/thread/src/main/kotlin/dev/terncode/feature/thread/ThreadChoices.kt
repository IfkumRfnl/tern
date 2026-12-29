package dev.terncode.feature.thread

/** Which steps of the agent's work stand in the thread. Questions, approvals and errors always do. */
enum class ToolVisibility(val title: String) { All("All"), Failed("Failed only"), None("None"), Answers("Answers only") }

/** What the user chose for all threads. Set by the app, before the first thread and when it changes. */
object ThreadChoices {
    @Volatile
    var tools = ToolVisibility.All

    /** A thread opens at the user's last message, with the reply below it, instead of at its end. */
    @Volatile
    var opensAtLast = false

    /** T3 "Streaming haptics": the phone ticks while a reply is written. */
    @Volatile
    var streamTicks = false

    /** The name of a machine that this phone knows, by its id. */
    @Volatile
    var machineName: (String) -> String? = { null }

    /** Code is wrapped until the user says otherwise for a block. */
    @Volatile
    var wraps = false

    /** Of code, beside everything else that makes it larger. */
    @Volatile
    var codeScale = 1f

    /** Formulas and diagrams are drawn. */
    @Volatile
    var draws = true
}
