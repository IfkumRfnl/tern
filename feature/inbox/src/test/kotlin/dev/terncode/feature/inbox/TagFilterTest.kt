// The cases of T3 Code packages/client-runtime/src/state/threadTagFilter.test.ts ("hiddenThreadKeys") at 2fe9f932 (MIT,
// see NOTICE). The pull request rows of `visibleLinkedThreads` are not ported: the inbox has none.
package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.sync.TagFilter
import dev.terncode.feature.inbox.sync.TagFiltered
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.ShellThread
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TagFilterTest {
    private val local = "local"
    private val linked = "linked"

    private fun thread(id: String, tags: List<String>, parent: Pair<String, String>? = null, delegatedFrom: Pair<String, String>? = null): ShellThread {
        val lineage = """{"parentThreadId":${parent?.let { "\"${it.first}\"" } ?: "null"},"relationshipToParent":${parent?.let { "\"${it.second}\"" } ?: "null"},"rootThreadId":"${parent?.first ?: id}"}"""
        val from = delegatedFrom?.let { ""","delegatedFrom":{"environmentId":"${it.first}","threadId":"${it.second}","title":"parent"}""" }.orEmpty()
        val t = """{"id":"$id","projectId":"p","title":"$id","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-01T00:00:00.000Z","tags":${tags.joinToString(",", "[", "]") { "\"$it\"" }},"lineage":$lineage$from}"""
        return DirectDecoder.shellPage("""{"snapshotSequence":1,"threads":[$t],"counts":[]}""").single()
    }

    private val localThreads = listOf(
        thread("private", listOf("private")),
        thread("private-subagent", emptyList(), "private" to "subagent"),
        thread("private-fork", emptyList(), "private" to "fork"),
        thread("plain", emptyList()),
        thread("plain-private-side-chat", listOf("private"), "plain" to "subagent"),
    )
    private val linkedThreads = listOf(
        thread("delegated-from-private", emptyList(), delegatedFrom = local to "private"),
        thread("linked-client", listOf("client")),
    )

    private fun hiddenIds(localTags: List<String>?, linkedTags: List<String>?) =
        TagFilter.hidden(listOf(TagFiltered(local, localThreads, localTags), TagFiltered(linked, linkedThreads, linkedTags))).map { it.text }.sorted()

    private fun key(environmentId: String, id: String) = ThreadKey(environmentId, id)

    @Test
    fun `hides a tagged thread with its subagents and linked tasks, but not its forks`() {
        assertEquals(listOf(key(local, "private"), key(local, "private-subagent"), key(linked, "delegated-from-private")).map { it.text }.sorted(), hiddenIds(listOf("private"), null))
    }

    @Test
    fun `judges an archive page against live hidden parents`() {
        val archived = TagFilter.hidden(listOf(TagFiltered(linked, listOf(linkedThreads[0]), null)), setOf(key(local, "private")))
        assertEquals(setOf(key(linked, "delegated-from-private")), archived)
    }

    @Test
    fun `hides a child whose parent is not loaded while any environment hides tags`() {
        val orphan = thread("orphan-task", emptyList(), delegatedFrom = local to "archived")
        fun keys(localTags: List<String>?, linkedTags: List<String>?) =
            TagFilter.hidden(listOf(TagFiltered(local, emptyList(), localTags), TagFiltered(linked, listOf(orphan), linkedTags)))
        assertEquals(setOf(key(linked, "orphan-task")), keys(listOf("private"), null))
        assertEquals(setOf(key(linked, "orphan-task")), keys(null, listOf("client")))
        assertEquals(emptySet<ThreadKey>(), keys(null, null))
    }

    @Test
    fun `applies each environment's own tags`() {
        assertEquals(listOf(key(linked, "linked-client").text), hiddenIds(null, listOf("client", "private")))
    }

    /** T3 `hiddenThreadTagsAtom`: trimmed, and off unless the switch is on and a tag is left. */
    @Test
    fun `the machine's setting gives the tags, trimmed, only while it is on`() {
        fun tags(hide: String, list: String) = TagFilter.hiddenTags(Json.parseToJsonElement(hide), Json.parseToJsonElement(list))
        assertEquals(listOf("private", "client"), tags("true", """[" private","client ",""]"""))
        assertNull(tags("false", """["private"]"""))
        assertNull(tags("true", """["  "]"""))
    }
}
