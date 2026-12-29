// Agent layouts after T3 Code apps/mobile/src/features/threads/agentThreadRowLayout.ts and
// packages/client-runtime/src/threadRowLayout.ts (sidebarRowLayoutEditedAt) at bd8b92385. MIT, see NOTICE.
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.text
import dev.terncode.feature.inbox.model.RowLayout
import dev.terncode.feature.inbox.model.SwipeChoice
import dev.terncode.feature.inbox.row.RowChoices
import dev.terncode.feature.inbox.rows.RowChooser
import dev.terncode.feature.settings.Prefs
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** The thread rows the user, or an agent on a machine, arranged: kept in the phone's prefs, drawn from [RowChoices]. */
internal class RowLayouts(private val prefs: PhonePrefs) : RowChooser {
    // A change here is always the newest, whatever a machine's clock said before.
    override fun layout(next: RowLayout) = prefs.change { it.copy(rowLayout = next.json().toString(), rowLayoutSetAt = maxOf(Instant.now().toString(), it.rowLayoutSetAt)) }

    override fun swipes(next: SwipeChoice) = prefs.change { it.copy(swipes = next.code()) }

    override fun tint(on: Boolean) = prefs.change { it.copy(groupTint = on) }

    /** A machine's settings came: a layout an agent set there after the last change here is taken over, once. Any thread. */
    fun told(config: JsonElement) {
        val settings = config.at("settings")
        val at = settings.text("defaultSidebarRowLayoutSetAt")?.takeIf { it.isNotEmpty() } ?: return
        val (setAt, layout) = RowLayout.newest(listOf(at to settings.at("defaultSidebarRowLayout")), prefs.prefs.value.rowLayoutSetAt) ?: return
        prefs.change { if (setAt > it.rowLayoutSetAt) it.copy(rowLayout = RowLayout.of(layout).json().toString(), rowLayoutSetAt = setAt) else it }
    }

    companion object {
        fun choose(p: Prefs) {
            RowChoices.groupTint = p.groupTint
            RowChoices.swipes = SwipeChoice.of(p.swipes)
            RowChoices.layout = if (p.rowLayout.isEmpty()) RowLayout.DEFAULT else RowLayout.of(runCatching { Json.parseToJsonElement(p.rowLayout) }.getOrNull())
        }
    }
}
