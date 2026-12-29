package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.browser.BrowserHome
import dev.terncode.feature.browser.BrowserHost
import dev.terncode.feature.browser.LocalModel
import dev.terncode.feature.browser.LocalPage
import dev.terncode.feature.browser.StreamModel
import dev.terncode.feature.browser.StreamPage
import dev.terncode.feature.browser.TabsModel
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.live.SharedFiles
import dev.terncode.nav.Destination
import java.io.File

/** The browser: `Browser/<machine>/<thread>`, a tab as `…/tab/<id>`, a page on this phone as `…/local/<address>`. */
internal class BrowserFeature(private val app: AppModel) : Feature {
    private val tabs = Opened<TabsModel>(app)
    private val streams = Opened<StreamModel>(app)
    private val pages = Opened<LocalModel>(app)

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.At ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val host = remember(to, context) { Host(app, to, context) }
        val local = { address: String -> app.stack.push(local(to[0], to[1], address)).let { } }
        val front = rememberFront(app, to)
        when (to[2]) {
            "local" -> LocalPage(theme, pages.of(to) { LocalModel(backend.calls(to[0]), to[3]) }, overlays, host, front, onBack)
            "tab" -> StreamPage(theme, streams.of(to) { StreamModel(backend.calls(to[0]), to[1], to[3]) }, tabs.of(to) { TabsModel(backend.calls(to[0]), to[1], { app.overlays?.toast(it) }) }, overlays, host, local, front, onBack)
            else -> BrowserHome(theme, tabs.of(to) { TabsModel(backend.calls(to[0]), to[1], { app.overlays?.toast(it) }) }, overlays, { app.stack.push(Destination.At(FeatureKey.Browser, to[0], to[1], "tab", it.id)) }, local, onBack)
        }
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    private class Host(private val app: AppModel, private val to: Destination.At, private val context: Context) : BrowserHost {
        override fun external(address: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE))

        override fun copy(text: String) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.overlays?.toast("Copied")
        }

        override fun share(text: String) = start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

        override val quote: ((String) -> Unit)? = if (to[1].isEmpty()) null else { text -> app.phone?.backend?.give(ThreadKey(to[0], to[1]), text) }

        override fun clipboard(): String? = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

        override fun keep(name: String): File? = SharedFiles.kept(context, name, ByteArray(0))

        override fun view(file: File) {
            app.stack.push(FilesFeature.local(file))
        }

        override fun share(file: File) = start(
            Intent.createChooser(Intent(Intent.ACTION_SEND).setType(SharedFiles.typeOf(file.name)).putExtra(Intent.EXTRA_STREAM, SharedFiles.uri(context, file)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null),
        )

        private fun start(intent: Intent) {
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                app.overlays?.toast("Nothing on this phone opens that")
            }
        }
    }

    companion object {
        fun home(environmentId: String, threadId: String) = Destination.At(FeatureKey.Browser, environmentId, threadId, "")

        fun local(environmentId: String, threadId: String, address: String) = Destination.At(FeatureKey.Browser, environmentId, threadId, "local", address)
    }
}
