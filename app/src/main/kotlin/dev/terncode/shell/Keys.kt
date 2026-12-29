package dev.terncode.shell

import android.view.KeyEvent
import dev.terncode.nav.Destination

/** What a key with Ctrl does, anywhere in the app. [what] is said in the settings. */
internal enum class KeyCommand(val keys: String) {
    Palette("Ctrl K"), NewThread("Ctrl N"), Settings("Ctrl ,"), Back("Ctrl ["), Files("Ctrl Shift E"), Terminal("Ctrl Shift T"), Review("Ctrl Shift D"), CopyLink("Ctrl Shift C"), Stop("Ctrl ."), Jump("Ctrl 1…9"), NextThread("Ctrl Shift ]"), LastThread("Ctrl Shift [");

    companion object {
        /** Null: not ours. [index] of a jump from 0. */
        fun of(key: Int, ctrl: Boolean, shift: Boolean, alt: Boolean): Pair<KeyCommand, Int>? {
            if (!ctrl || alt) return null
            if (!shift && key in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9) return Jump to key - KeyEvent.KEYCODE_1
            val command = when (key) {
                KeyEvent.KEYCODE_K -> Palette.takeIf { !shift }
                KeyEvent.KEYCODE_N -> NewThread.takeIf { !shift }
                KeyEvent.KEYCODE_COMMA -> Settings.takeIf { !shift }
                KeyEvent.KEYCODE_LEFT_BRACKET -> if (shift) LastThread else Back
                KeyEvent.KEYCODE_RIGHT_BRACKET -> NextThread.takeIf { shift }
                KeyEvent.KEYCODE_E -> Files.takeIf { shift }
                KeyEvent.KEYCODE_T -> Terminal.takeIf { shift }
                KeyEvent.KEYCODE_D -> Review.takeIf { shift }
                KeyEvent.KEYCODE_C -> CopyLink.takeIf { shift }
                KeyEvent.KEYCODE_PERIOD -> Stop.takeIf { !shift }
                else -> null
            }
            return command?.let { it to 0 }
        }
    }
}

/** True when the key was one of the app's. A terminal in front has all keys but the palette's. */
internal fun AppModel.key(event: KeyEvent, back: () -> Unit): Boolean {
    val (command, index) = KeyCommand.of(event.keyCode, event.isCtrlPressed, event.isShiftPressed, event.isAltPressed) ?: return false
    val top = stack.top.value
    if (top is Destination.At && top.feature == FeatureKey.Terminal.name && !event.isShiftPressed) return false
    if (event.action != KeyEvent.ACTION_DOWN) return true
    if (event.repeatCount > 0) return true
    val thread = stack.staying.lastOrNull { it.value is Destination.Thread }?.value as? Destination.Thread
    when (command) {
        KeyCommand.Palette -> if (top !is Destination.At || top.feature != FeatureKey.Palette.name) stack.push(Destination.At(FeatureKey.Palette)) else back()
        KeyCommand.NewThread -> stack.push(Destination.NewThread())
        KeyCommand.Settings -> stack.push(Destination.Settings)
        KeyCommand.Back -> if (stack.canPop) back()
        KeyCommand.Jump -> inbox.source.state.value.sections.flatMap { it.rows }.getOrNull(index)?.let { show(Destination.Thread(it.key.environmentId, it.key.threadId)) }
        KeyCommand.NextThread, KeyCommand.LastThread -> {
            val rows = inbox.source.state.value.sections.flatMap { it.rows }
            val at = rows.indexOfFirst { it.key.environmentId == thread?.environmentId && it.key.threadId == thread.threadId }
            val next = if (at < 0) 0 else at + if (command == KeyCommand.NextThread) 1 else -1
            rows.getOrNull(next)?.let { show(Destination.Thread(it.key.environmentId, it.key.threadId)) }
        }
        else -> if (thread != null) (features[FeatureKey.Thread] as? ThreadFeature)?.key(thread, command)
    }
    return true
}
