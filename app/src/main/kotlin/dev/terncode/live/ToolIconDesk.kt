// Where a server's icon is asked for follows T3 Code apps/mobile/src/features/threads/McpServerIconsContext.tsx at
// bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import androidx.compose.ui.graphics.ImageBitmap
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.asText
import dev.terncode.calls.at
import dev.terncode.calls.fields
import dev.terncode.calls.flag
import dev.terncode.calls.maybe
import dev.terncode.calls.value
import dev.terncode.feature.thread.model.ToolIcon
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import dev.terncode.feature.thread.view.Pictures
import dev.terncode.feature.thread.view.ToolPictures
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The icons of one machine's tools, all from the machine. What did not come is left alone for a while, however often its row comes into sight. */
internal class ToolIconDesk(private val calls: MachineCalls, private val pictures: Pictures, private val now: () -> Long = System::currentTimeMillis) : ToolPictures {
    @Volatile
    private var servers: Map<String, AttachmentMark> = emptyMap()
    private var askedAt = 0L
    private val asking = Mutex()
    private val missing = ConcurrentHashMap<String, Long>()

    override fun ready(icon: ToolIcon, dark: Boolean, side: Int): ImageBitmap? = markOf(icon, dark)?.let { pictures.ready(it, side) }

    override suspend fun load(icon: ToolIcon, dark: Boolean, side: Int): ImageBitmap? {
        // What the machine says of its gateway, and the machine itself, are waited for as long as the row is in sight.
        if (icon is ToolIcon.Server) {
            calls.config.first { it.at("settings").maybe("mcpGatewayEnabled") != null }
            calls.online.first { it }
            askServers()
        } else if (icon is ToolIcon.App && ready(icon, dark, side) == null) calls.online.first { it }
        val mark = markOf(icon, dark) ?: return null
        missing[mark.id]?.let { if (now() - it < PAUSE) return null }
        val picture = pictures.load(mark, side)
        // Not there because the machine is not: it is asked again.
        if (picture != null) missing.remove(mark.id) else if (calls.online.value) missing[mark.id] = now()
        return picture
    }

    private fun markOf(icon: ToolIcon, dark: Boolean): AttachmentMark? = when (icon) {
        is ToolIcon.Inline -> PictureMarks.inline(if (dark) icon.dark else icon.light)
        is ToolIcon.App -> PictureMarks.app(icon.id, icon.name)
        is ToolIcon.Server -> servers[icon.name]
    }

    /** Once for all rows. Only a machine whose gateway is on knows them. */
    private suspend fun askServers() = asking.withLock {
        if (!calls.config.value.at("settings").flag("mcpGatewayEnabled") || askedAt != 0L && now() - askedAt < PAUSE) return@withLock
        val answer = calls.ask("mcpGateway.serverIcons").value
        if (answer == null && !calls.online.value) return@withLock
        askedAt = now()
        if (answer != null) servers = answer.at("icons").fields.mapNotNull { (name, icon) -> icon.asText?.let { PictureMarks.inline(it) }?.let { name.lowercase() to it } }.toMap()
    }

    private companion object {
        const val PAUSE = 10 * 60_000L
    }
}
