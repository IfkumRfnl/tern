package dev.terncode.feature.pulls

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PullStackTest {
    private fun stack(layers: String) = PullStack().also { it.take(Json.parseToJsonElement("""{"id":"s","number":9,"url":"u","base":"main","layers":[$layers]}""")) }

    @Test
    fun `a merge through a layer lands the open ones below it and pins their heads`() {
        val s = stack(
            """{"number":1,"headBranch":"a","state":"merged"},{"number":2,"headBranch":"b","state":"open","headSha":"b2"},
               {"number":3,"headBranch":"c","state":"open","headSha":"c3"},{"number":4,"headBranch":"d","state":"open","headSha":"d4"}""",
        )
        val scope = s.scope(3)
        assertEquals(listOf(2, 3), scope.layers)
        assertEquals(listOf(2 to "b2", 3 to "c3"), scope.heads)
        assertNull(scope.reason)
        assertNotNull(stack("""{"number":2,"headBranch":"b","state":"open","isDraft":true,"headSha":"b2"},{"number":3,"headBranch":"c","state":"open","headSha":"c3"}""").scope(3).reason, "a draft layer")
        assertNotNull(stack("""{"number":2,"headBranch":"b","state":"open"},{"number":3,"headBranch":"c","state":"open","headSha":"c3"}""").scope(3).reason, "a head not known")
    }

    @Test
    fun `a server that merges stacks refuses a single merge until the host said there is no stack`() {
        val p = Pull(PullKey("e", "p", "github.com", "acme/rocket", 3), Json.parseToJsonElement("""{"capabilities":{"stacks":true,"stackActions":true}}"""))
        val s = PullStack()
        assertNotNull(s.blocks(p), "not asked yet")
        s.take(kotlinx.serialization.json.JsonNull)
        assertNull(s.blocks(p), "the host said: no stack")
        s.take(Json.parseToJsonElement("""{"number":9,"base":"main","layers":[{"number":3,"state":"open","headBranch":"c"}]}"""))
        assertNotNull(s.blocks(p), "its layer's head is not known")
    }
}
