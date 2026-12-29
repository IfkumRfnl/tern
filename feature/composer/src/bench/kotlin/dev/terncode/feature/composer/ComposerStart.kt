package dev.terncode.feature.composer

import android.os.Handler
import android.os.Looper
import dev.terncode.feature.composer.fake.FakeNewThread
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import dev.terncode.feature.composer.newthread.NewThreadSource
import kotlinx.coroutines.MainScope

/** The bench build's new thread: made-up projects and models, and pickers that pick at once. */
object ComposerStart {
    private var count = 0

    fun newThread(): NewThreadSource = FakeNewThread(MainScope())

    fun pick(kind: PickKind, put: (Attachment) -> Unit): Boolean {
        val id = "a${count++}"
        val a = if (kind == PickKind.Files) {
            Attachment(id, AttachmentKind.File, "bench-results.csv", uploading = true)
        } else {
            Attachment(id, AttachmentKind.Image, "Picture ${count}", tint = count, uploading = true)
        }
        put(a)
        Handler(Looper.getMainLooper()).postDelayed({ put(a.copy(uploading = false, progress = 100, remoteId = id)) }, UPLOAD_MS)
        return true
    }

    private const val UPLOAD_MS = 1100L
}
