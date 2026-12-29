// After T3 Code apps/mobile/src/features/browser/PreviewStreamWebView.tsx (the file chooser card, offerDownload) at 678a906e. MIT, see NOTICE.
package dev.terncode.feature.browser

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** "The page asks for a file." Choose sends what is picked to the page; Cancel (or nothing picked) closes its picker. */
@Composable
internal fun ChooserCard(theme: Theme, model: StreamModel, overlays: Overlays, c: Chooser) {
    val context = LocalContext.current
    var sending by remember(c.id) { mutableStateOf(false) }
    fun send(picked: List<Uri>) {
        sending = true
        overlays.launch {
            val why = sendFiles(model.calls, context, model.threadId, model.tabId, c, picked)
            sending = false
            if (why != null) overlays.toast("Could not send the files to the page: $why")
        }
    }
    val one = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { send(listOfNotNull(it)) }
    val many = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { send(it) }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth().surface(theme.bg.overlay, theme.stroke.subtle, 24.dp).padding(14.dp), Arrangement.spacedBy(10.dp)) {
        Text(if (c.multiple) "The page asks for files." else "The page asks for a file.", Type.bodyM, theme.text.primary)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
            Button(theme, "Cancel", kind = ButtonKind.Quiet, small = true, enabled = !sending) { send(emptyList()) }
            Button(theme, if (c.multiple) "Choose files" else "Choose file", kind = ButtonKind.Secondary, small = true, enabled = !sending) {
                val types = arrayOf("*/*")
                if (c.multiple) many.launch(types) else one.launch(types)
            }
        }
    }
}

/** T3 BrowserPreviewRouteScreen `pdfUri`: the tab is one of the machine's PDFs; it opens in the phone's PDF view. */
@Composable
internal fun PdfCard(theme: Theme, model: StreamModel, overlays: Overlays, host: BrowserHost, pdf: PdfAsset) {
    var fetching by remember(pdf.path) { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth().surface(theme.bg.overlay, theme.stroke.subtle, 24.dp).padding(14.dp), Arrangement.spacedBy(10.dp)) {
        Text("This tab shows a PDF.", Type.bodyM, theme.text.primary)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
            Button(theme, "Open PDF", kind = ButtonKind.Secondary, small = true, enabled = !fetching) {
                fetching = true
                overlays.launch {
                    val file = host.keep(pdf.name)
                    val ok = file != null && fetchPdf(model.calls, pdf, file)
                    fetching = false
                    if (ok) host.view(file!!) else overlays.toast("Could not open the PDF")
                }
            }
        }
    }
}

/** T3 `offerDownload`: "Downloaded <name>" → Save or share / Not now. */
@Composable
internal fun Transfers(model: StreamModel, overlays: Overlays, host: BrowserHost) {
    val o = model.offered
    LaunchedEffect(o) {
        if (o == null) return@LaunchedEffect
        model.offered = null
        overlays.choose("Downloaded ${o.name}", listOf(Choice(true, "Save or share", icon = Icons.Share), Choice(false, "Not now", icon = Icons.Close)), find = false) { save ->
            if (!save) return@choose
            overlays.launch {
                val file = host.keep(o.name)
                if (file == null || !fetchDownload(model.calls, model.threadId, model.tabId, o, file)) overlays.toast("Could not save the download") else host.share(file)
            }
        }
    }
}
