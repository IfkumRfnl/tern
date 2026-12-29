package dev.terncode.shell

import dev.terncode.live.Picked

/** A large paste as a text file of the message of [draftKey] (T3's createPastedTextComposerAttachment). False: no machine to send to. */
internal fun attachPasted(app: AppModel, draftKey: String, name: String, text: String): Boolean {
    val backend = app.phone?.backend ?: return false
    val bytes = text.toByteArray(Charsets.UTF_8)
    backend.attachments.add(draftKey, listOf { Picked(name, "text/plain") { bytes.inputStream() } })
    return true
}
