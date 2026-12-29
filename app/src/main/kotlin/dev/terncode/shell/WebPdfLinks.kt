package dev.terncode.shell

import dev.terncode.live.FileDesk
import kotlinx.coroutines.launch

/**
 * An address on the web from a message or a file: a PDF opens in the app's PDF view, as T3's ThreadFeed opens one
 * (`ThreadFeed.tsx` `isPdfFile` → `openPreview`), fetched by the guarded web fetch. Anything else, or a PDF that did not
 * come (refused, too large, not a PDF), goes to [browse] as before.
 */
internal fun openWebLink(app: AppModel, address: String, browse: () -> Unit) {
    val files = app.phone?.backend?.files
    if (files == null || !FileDesk.isWebPdf(address)) return browse()
    app.overlays?.toast("Fetching the PDF…")
    app.scope.launch {
        val here = files.webPdf(address)
        if (here != null) app.stack.push(FilesFeature.local(here)) else browse()
    }
}
