package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Type
import dev.terncode.feature.render.McpApp
import dev.terncode.feature.render.McpPhone
import dev.terncode.feature.thread.model.AppRef
import dev.terncode.feature.thread.model.PageRef
import dev.terncode.live.SharedFiles
import dev.terncode.live.order
import dev.terncode.nav.Destination
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** What an app of a thread gets of the phone. Nothing without the user's word, and every word is asked for here. */
internal class McpPages(private val app: AppModel, private val context: Context, private val environmentId: String, private val threadId: String, private val large: (() -> Unit)?) : McpPhone {
    override suspend fun document(resource: JsonObject): File? = app.phone?.backend?.files?.fetch(environmentId, resource, "app.html", again = false)

    override suspend fun allows(title: String, text: String, action: String): Boolean {
        val overlays = app.overlays ?: return false
        // Only over its own thread or page, and one at a time.
        val top = app.stack.top.value
        val isFront = (top as? Destination.Thread)?.threadId == threadId || (top as? Destination.At)?.let { it.feature == FeatureKey.Page.name && it[1] == MARK && it[3] == threadId } == true
        if (!isFront || overlays.isOpen) return false
        val said = CompletableDeferred<Boolean>()
        overlays.openSheet(title, onClosed = { said.complete(false) }) { sheet ->
            Column(Modifier.fillMaxWidth().sheetBottom(16.dp)) {
                SheetHeader(overlays.theme, title)
                Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
                    Text(text, Type.codeS, overlays.theme.text.secondary, Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(overlays.theme, "Cancel", Modifier.weight(1f)) { sheet.close() }
                        Button(overlays.theme, action, Modifier.weight(1f), ButtonKind.Primary) {
                            said.complete(true)
                            sheet.close()
                        }
                    }
                }
            }
        }
        return said.await()
    }

    override fun open(url: String): Boolean = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    override suspend fun send(text: String) {
        val calls = app.phone?.backend?.calls(environmentId) ?: return
        calls.order("message.dispatch", threadId) {
            put("messageId", "message-${UUID.randomUUID()}")
            put("text", text)
            putJsonArray("attachments") { }
            putJsonObject("dispatchMode") { put("type", "queue_after_active") }
            put("createdBy", "user")
            put("creationSource", "mobile")
        }?.let { throw dev.terncode.feature.render.McpRefusal(it) }
    }

    /** Handed to another app, such as the one for files. */
    override suspend fun save(name: String, type: String, bytes: ByteArray): Boolean {
        val file = withContext(Dispatchers.IO) { SharedFiles.kept(context, name, bytes) } ?: return false
        return try {
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, SharedFiles.uri(context, file)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    override val fullScreen: (() -> Unit)? get() = large?.takeIf { (app.stack.top.value as? Destination.Thread)?.threadId == threadId && app.overlays?.isOpen != true }

    companion object {
        const val MARK = "app"

        fun at(environmentId: String, threadId: String, page: PageRef, a: AppRef) = Destination.At(FeatureKey.Page, environmentId, MARK, page.title, threadId, a.itemId, page.attachmentId, a.server, a.tool, a.uri, a.csp, a.permissions)

        fun of(to: Destination.At) = McpApp(to[4], to[5], to[6], to[7], to[8], json(to[9]), json(to[10]))

        fun of(page: PageRef, a: AppRef) = McpApp(a.itemId, page.attachmentId, a.server, a.tool, a.uri, json(a.csp), json(a.permissions))

        private fun json(s: String): JsonElement? = if (s.isEmpty()) null else runCatching { Json.parseToJsonElement(s) }.getOrNull()
    }
}
