package dev.terncode.feature.composer.model

/** What a tap on send does now. While a run is on it follows the user's setting, and queues where it cannot steer. */
fun sendMode(activity: RunActivity): SendMode = when {
    !activity.running -> SendMode.Start
    activity.followUp == FollowUp.Steer && activity.canSteer -> SendMode.Steer
    else -> SendMode.Queue
}

/** What a screen reader says. */
fun sendLabel(activity: RunActivity, answering: Boolean): String = when {
    answering -> "Send answer"
    sendMode(activity) == SendMode.Queue -> "Queue message"
    sendMode(activity) == SendMode.Steer -> "Steer with message"
    else -> "Send"
}

enum class SendChoice(val label: String, val says: String? = null) {
    Restart("Restart", "Stops the run and sends this now"),
    Steer("Steer", "Joins the run at the next step"),
    Queue("Queue", "Sends when this run ends"),
}

/** The long-press menu, top to bottom; the nearest to the thumb is the last one. Without a run there is nothing to choose. */
fun sendChoices(activity: RunActivity): List<SendChoice> = when {
    !activity.running -> emptyList()
    activity.canSteer -> listOf(SendChoice.Restart, SendChoice.Steer, SendChoice.Queue)
    else -> listOf(SendChoice.Restart, SendChoice.Queue)
}

/** The line under a message. [edit], [retry] and [discard] say which buttons it has; [discard] is what the user has to agree to. */
data class SendLine(val text: String, val bad: Boolean = false, val retry: String? = null, val edit: Boolean = false, val discard: String? = null)

/** What the user is told before a message is dropped that nobody can look up (decision 008). */
const val MAY_HAVE_ARRIVED = "This message may have been delivered. Drop it?"

/** The same for one that has never left the phone. */
const val HAS_NOT_LEFT = "This message was not sent. Drop it?"

fun sendLine(state: SendState, note: String = "", canEdit: Boolean = true): SendLine? = when (state) {
    SendState.Sending -> SendLine(note.ifBlank { "Sending" })
    SendState.Waiting -> SendLine("Waiting for ${note.ifBlank { "the machine" }}", edit = canEdit, discard = HAS_NOT_LEFT)
    SendState.Sent -> SendLine("Sent")
    SendState.Retrying -> SendLine("Not confirmed, retrying")
    // It may have arrived: a second one under another id must not be possible (decision 008, 1).
    SendState.Unknown -> SendLine("Not confirmed", retry = "Retry")
    SendState.NotDelivered -> SendLine("Not delivered", bad = true, retry = "Retry", edit = canEdit)
    SendState.NotSent -> SendLine("Not sent", bad = true, retry = "Send now", edit = true)
    SendState.Refused -> SendLine(if (note.isBlank()) "Refused" else "Refused: $note", bad = true, edit = canEdit)
    SendState.Unproven -> SendLine("Not confirmed", retry = "Send again")
    SendState.Unfindable -> SendLine("May have been delivered", discard = MAY_HAVE_ARRIVED)
    SendState.Unreadable -> SendLine("Cannot be read. May have been delivered", bad = true, discard = MAY_HAVE_ARRIVED)
    SendState.Done -> null
}

/** The chip shows where the thread stands only when that is not what new threads start with. */
fun showsAccess(run: RunSettings, defaults: RunSettings): Boolean = run.access != defaults.access
