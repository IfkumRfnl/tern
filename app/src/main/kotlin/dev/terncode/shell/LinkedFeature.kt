package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.ThreadScreen
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.WorkspaceTool
import dev.terncode.live.LinkedThread
import dev.terncode.markdown.Target
import dev.terncode.nav.Destination
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A thread on a machine that only another machine knows: `Linked/<the other>/<machine>/<thread>/<machine's name>/<title>`. */
internal class LinkedFeature(private val app: AppModel) : Feature {
    private class Open(val source: LinkedThread) : AutoCloseable {
        val model = ThreadModel(source)

        override fun close() {
            model.close()
            source.close()
        }
    }

    private val open = Opened<Open>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val overlays = app.overlays ?: return
        val backend = app.phone?.backend ?: return
        val context = LocalContext.current
        val it = open.of(to) { Open(LinkedThread(backend, to[0], to[1], to[2], to[3], to[4])) }
        val active = remember(to) { derivedStateOf { app.stack.top.value == to } }
        val host = remember(it, context, onBack) { Host(app, context, onBack) }
        DisposableEffect(it) { onDispose { } }
        ThreadScreen(theme, it.model, overlays, host, active) { modifier, _, _ -> Foot(theme, to, it.source, modifier) }
    }

    @Composable
    private fun Foot(theme: Theme, to: Destination.At, source: LinkedThread, modifier: Modifier) {
        val backend = app.phone?.backend ?: return
        val trouble by source.trouble.collectAsState()
        var busy by remember { mutableStateOf(false) }
        val via = backend.calls(to[0])
        Column(modifier.fillMaxWidth().surface(theme.bg.raised).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (trouble.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Text(trouble, Type.labelM, theme.status.dangerText, Modifier.weight(1f))
                Button(theme, "Try again", small = true) { source.again() }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Read only", Type.labelL, theme.text.primary)
                    Text("On ${to[3]}, through ${via.name}", Type.labelM, theme.text.secondary, maxLines = 1)
                }
                Button(theme, if (busy) "Asking…" else "Add ${to[3]}", kind = ButtonKind.Primary, small = true, enabled = !busy) {
                    busy = true
                    app.scope.launch {
                        val answer = via.ask("peerLinks.pairClient", buildJsonObject { put("environmentId", to[1]) })
                        busy = false
                        val v = answer.value
                        val url = v.list("urls").mapNotNull { (it as? JsonPrimitive)?.content }.firstOrNull()
                        val code = v.text("credential")
                        answer.trouble(via.name)?.let { app.overlays?.toast(it) }
                        // The machine that is found there is shown before anything is paired.
                        if (url != null && code != null) backend.desk.look("$url/#token=$code")
                        app.stack.push(Destination.Pairing)
                    }
                }
            }
        }
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    private class Host(private val app: AppModel, private val context: Context, private val onBack: () -> Unit) : ThreadHost {
        override val readOnly get() = true
        override fun back() = onBack()
        override fun copy(text: String) = context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
        override fun share(text: String) = start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
        override fun shareThread() = Unit
        override fun copyLink() = Unit
        override fun rename() = Unit
        override fun openLink(address: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))
        override fun openMention(target: Target) = elsewhere()
        override fun openAttachment(file: AttachmentMark) = elsewhere()
        override fun open(tool: WorkspaceTool) = elsewhere()

        private fun elsewhere() {
            app.overlays?.toast("That is on a machine this phone does not reach itself")
        }

        private fun start(intent: Intent) {
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                app.overlays?.toast("Nothing on this phone opens that")
            }
        }
    }
}
