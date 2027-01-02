// What is sent for T3 Captains, and where it is offered, follows T3 Code packages/client-runtime/src/state/captain.ts (captainMenuState)
// and packages/shared/src/composerTrigger.ts (parseCaptainCommand) at d623a105f (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.feature.composer.model.CommandDoes
import dev.terncode.feature.composer.model.SlashCommand
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.protocol.model.ShellThread
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.put

/** Captains of one machine: who can be one, who runs what, and the orders for it. */
internal object CaptainOrders {
    val Command = SlashCommand("captain", "Make this thread a captain that runs other threads", does = CommandDoes.BeCaptain)
    private val COMMAND = Regex("/captain(?=\\s|$)([\\s\\S]*)", RegexOption.IGNORE_CASE)

    /** What follows `/captain`, empty without anything; null for any other text. */
    fun promptOf(text: String): String? = COMMAND.matchEntire(text.trim())?.groupValues?.get(1)?.trim()

    /** T3's Labs setting. Off, the machine refuses new ones. */
    fun isOn(calls: MachineCalls): Boolean = (calls.config.value.at("settings")?.at("captainsEnabled") as? JsonPrimitive)?.booleanOrNull == true

    fun canBecome(t: ShellThread): Boolean = t.captain == null && t.archivedAt == null && ShellRows.isListed(t) && t.delegatedFrom == null

    /** Null when the machine took it, else what the user is told. So below. */
    suspend fun set(calls: MachineCalls, threadId: String, on: Boolean): String? = calls.order("thread.captain.set", threadId) { put("captain", on) }

    suspend fun assign(calls: MachineCalls, threadId: String, captainId: String): String? = calls.order("thread.captain.assign", threadId) { put("captainThreadId", captainId) }

    suspend fun release(calls: MachineCalls, threadId: String, captainId: String): String? = calls.order("thread.captain.assign", threadId) {
        put("captainThreadId", JsonNull)
        // Taken back only from the captain the user saw.
        put("expectedCaptainThreadId", captainId)
    }
}
