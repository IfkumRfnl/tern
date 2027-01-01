package dev.terncode.sync

import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.FileChangeItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.thread.ThreadData
import dev.terncode.sync.thread.ThreadResume

/** The threads that were left last, for coming back at once. As many as are small; a large one comes from the cache. */
internal class LeftThreads {
    private class Left(val resume: ThreadResume, val size: Long)

    private val threads = LinkedHashMap<String, Left>()
    private var size = 0L

    val ids: Set<String> get() = threads.keys

    fun take(threadId: String): ThreadResume? = threads.remove(threadId)?.let {
        size -= it.size
        it.resume
    }

    fun peek(threadId: String): ThreadResume? = threads[threadId]?.resume

    fun put(threadId: String, resume: ThreadResume) {
        take(threadId)
        val left = Left(resume, resume.state.data?.let(::sizeOf) ?: 0)
        if (left.size > MOST) return
        threads[threadId] = left
        size += left.size
        while (threads.size > MOST_THREADS || size > MOST) take(threads.keys.first())
    }

    fun clear() {
        threads.clear()
        size = 0
    }

    companion object {
        const val MOST_THREADS = 14

        /** Roughly, in characters. A window the server sends is 1 MiB at most; one the user extended can be any size. */
        const val MOST = 4L * 1024 * 1024
        private const val OF_A_RECORD = 200L

        fun sizeOf(data: ThreadData): Long =
            data.records.messages.sumOf { OF_A_RECORD + it.text.length } + data.items.sumOf { OF_A_RECORD + text(it) } + data.rows.size * OF_A_RECORD

        /** Where the bulk of a thread is. Bodies that messages have too are the same strings mostly, and counted twice. */
        private fun text(item: TurnItem): Long = when (item) {
            is CommandExecutionItem -> item.input.length.toLong() + (item.output?.length ?: 0)
            is FileChangeItem -> (item.diffStr?.length ?: 0).toLong() + (item.oldStr?.length ?: 0) + (item.newStr?.length ?: 0) + (item.changes?.text?.length ?: 0)
            is DynamicToolItem -> (item.input?.text?.length ?: 0).toLong() + (item.output?.text?.length ?: 0)
            is AssistantMessageItem -> item.text.length.toLong()
            is UserMessageItem -> item.text.length.toLong()
            else -> 0
        }
    }
}
