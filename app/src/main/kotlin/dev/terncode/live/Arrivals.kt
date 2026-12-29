package dev.terncode.live

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.nav.Destination

/** What another app, a link, a shortcut or the widget brings. */
internal object Arrivals {
    const val NEW = "tern://new"
    const val USAGE = "tern://usage"

    fun thread(key: ThreadKey): String = "tern://thread/${Uri.encode(key.environmentId)}/${Uri.encode(key.threadId)}"

    /** Where it leads; what it holds is put into the new thread's message. Null: it brings nothing. Once for each intent. */
    fun take(context: Context, intent: Intent, backend: Backend, say: (String) -> Unit): Destination? {
        if (intent.getBooleanExtra(TAKEN, false)) return null
        val to = when (intent.action) {
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> shared(context.applicationContext, intent, backend)
            Intent.ACTION_VIEW -> intent.dataString?.let { link(it, backend, say) }
            else -> null
        }
        if (to != null) intent.putExtra(TAKEN, true)
        return to
    }

    private fun shared(context: Context, intent: Intent, backend: Backend): Destination? {
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim()
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().trim()
        val words = listOf(subject.takeIf { it !in text }.orEmpty(), text).filter { it.isNotEmpty() }.joinToString("\n").take(MOST)
        @Suppress("DEPRECATION")
        val files = if (intent.action == Intent.ACTION_SEND) listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)) else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        if (words.isEmpty() && files.isEmpty()) return null
        if (files.isEmpty()) PastedLinks.of(words)?.let { return pasted(it, backend) }
        if (words.isNotEmpty()) backend.giveNew(words + "\n")
        if (files.isNotEmpty()) backend.attachments.add(Drafts.NEW, files.take(MOST_FILES).map { uri -> { PickedUri(context, uri).picked() } })
        return Destination.NewThread()
    }

    internal fun link(address: String, backend: Backend, say: (String) -> Unit): Destination? {
        PastedLinks.of(address)?.let { return pasted(it, backend) }
        val uri = Uri.parse(address)
        if (uri.scheme == "tern" && uri.host == "thread" && uri.pathSegments.size == 2) return Destination.Thread(uri.pathSegments[0], uri.pathSegments[1])
        if (uri.scheme == "tern" && uri.host == "usage") return Destination.Usage
        val isNew = (uri.scheme == "tern" && uri.host == "new") || (uri.scheme == "https" && uri.host == "app.t3.codes" && uri.path?.trimEnd('/') == "/new")
        if (!isNew) return null
        return PromptArrival.open(uri.encodedQuery.orEmpty(), backend, say)
    }

    /** Where a link that came on its own leads. A pairing link is looked up at once and waits there for the user's yes. */
    fun pasted(link: Pasted, backend: Backend): Destination = when (link) {
        is Pasted.Pairing -> {
            backend.desk.look(link.link)
            Destination.Pairing
        }
        is Pasted.Thread -> Destination.Thread(link.key.environmentId, link.key.threadId)
    }

    private val HIDDEN = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F-\\u009F\\u00AD\\u034F\\u061C\\u115F\\u1160\\u17B4\\u17B5\\u180B-\\u180F\\u200B\\u200C\\u200E\\u200F\\u202A-\\u202E\\u2060-\\u206F\\u3164\\uFE00-\\uFE0D\\uFEFF\\uFFA0\\uFFF0-\\uFFFB\\x{1BCA0}-\\x{1BCA3}\\x{1D173}-\\x{1D17A}\\x{E0000}-\\x{E0FFF}]")

    /** Without what a model would read and a person would not see; and how much that was. */
    internal fun visible(raw: String): Pair<String, Int> {
        val plain = raw.replace(Regex("\\r\\n?|[\\u2028\\u2029]"), "\n")
        val hidden = HIDDEN.findAll(plain).count()
        return HIDDEN.replace(plain, "").trim() to hidden
    }

    private const val TAKEN = "dev.terncode.taken"
    private const val MOST = 100_000
    private const val MOST_FILES = 20
}
