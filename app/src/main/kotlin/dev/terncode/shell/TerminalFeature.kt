package dev.terncode.shell

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.terncode.design.tokens.Fonts
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.files.Place
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.terminal.ScriptRun
import dev.terncode.feature.terminal.TerminalHost
import dev.terncode.feature.terminal.TerminalModel
import dev.terncode.feature.terminal.TerminalPage
import dev.terncode.feature.terminal.TerminalPlace
import dev.terncode.feature.terminal.TerminalQuote
import dev.terncode.live.ContextPiece
import dev.terncode.nav.Destination
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The terminals of a thread: `Terminal/<machine>/<thread>/<folder>/<worktree>/<project>/<terminal>`. */
internal class TerminalFeature(private val app: AppModel) : Feature {
    private val models = Opened<TerminalModel>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val model = models.of(to) { TerminalModel(backend.calls(to[0]), TerminalPlace(to[1], to[2], to[3]), to[5], { app.overlays?.toast(it) }) }
        val host = remember(to, context) { Host(app, to, context) }
        TerminalPage(theme, model, overlays, host, onBack)
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    private class Host(private val app: AppModel, private val to: Destination.At, private val context: Context) : TerminalHost {
        override val fonts: Pair<Typeface, Typeface> get() = Fonts.code(context.resources, 400) to Fonts.code(context.resources, 600)
        override var textSize: Float
            get() = app.phone?.backend?.prefs?.prefs?.value?.terminalText ?: 12f
            set(value) {
                app.phone?.backend?.prefs?.change { it.copy(terminalText = value) }
            }

        override fun copy(text: String) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.overlays?.toast("Copied")
        }

        /** As T3's `terminal` record (composerContext.ts): it goes with the next message, and the agent knows it for output. */
        override val quote: ((TerminalQuote) -> String?)? = { q ->
            val text = q.text.trimEnd()
            val lines = text.lines()
            when {
                text.isBlank() -> "There is nothing in it"
                text.length > MOST_QUOTED -> "Too much for one message. Select fewer lines"
                else -> null.also {
                    val id = "terminal-${System.currentTimeMillis()}"
                    val first = lines.first { it.isNotBlank() }.trim()
                    val record = buildJsonObject {
                        put("version", 1)
                        put("contextId", id)
                        put("label", "${q.label}: " + first.take(60))
                        put("kind", "terminal")
                        put("terminalId", q.id)
                        put("terminalLabel", q.label)
                        put("lineStart", 1)
                        put("lineEnd", lines.size)
                        put("text", text)
                    }
                    app.phone?.backend?.contexts?.add(ThreadKey(to[0], to[1]), ContextPiece(id, "${q.label}: " + first.take(24), record))
                }
            }
        }

        override val scripts: List<ScriptRun> get() = scriptsOf(app, to[0], to[4])
        override val root: String get() = app.phone?.backend?.projectPath(to[0], to[4]).orEmpty()
    }

    companion object {
        /** T3's COMPOSER_CONTEXT_TERMINAL_TEXT_MAX_CHARS. */
        private const val MOST_QUOTED = 64_000

        fun of(place: Place, worktree: String, projectId: String, terminal: String = "") = Destination.At(FeatureKey.Terminal, place.environmentId, place.threadId, place.folder, worktree, projectId, terminal)
    }
}
