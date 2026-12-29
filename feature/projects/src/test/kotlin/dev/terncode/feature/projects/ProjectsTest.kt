package dev.terncode.feature.projects

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ProjectsTest {
    @Test
    fun `the folder of an address`() {
        assertEquals("quill", folderOf("https://github.com/owner/quill.git?x=1"))
        assertEquals("quill", folderOf("git@host:owner/quill.git"))
        assertEquals("", folderOf("https://github.com"))
        assertEquals("quill", folderOf("owner/quill"))
        assertEquals("quill", folderOf("ssh://host/srv/quill/.git"))
        assertEquals("https://github.com/owner/quill.git", cloneAddress("gh repo clone owner/quill"))
        assertEquals("git@host:owner/quill.git", cloneAddress(" git clone git@host:owner/quill.git"))
        assertEquals("git clone --depth 1 https://x.y/z", cloneAddress("git clone --depth 1 https://x.y/z"))
    }

    @Test
    fun `paths of both kinds`() {
        assertEquals("C:\\work\\quill", join("C:\\work", "quill"))
        assertEquals("~/quill", join("~/", "quill"))
        assertEquals("C:\\", parentOf("C:\\work\\"))
        assertEquals("/", parentOf("/srv"))
        assertNull(parentOf("C:"))
        assertEquals("quill", lastOf("C:\\work\\quill\\"))
    }

    @Test
    fun `a script keeps what is not shown`() {
        val raw = Json.parseToJsonElement("""{"id":"a","name":"Dev","command":"x","icon":"play","runOnWorktreeCreate":false,"previewUrl":"http://a","async":true}""") as JsonObject
        val new = Script.of(raw).copy(preview = "", onCreate = true).encode(raw)
        assertEquals("""{"id":"a","name":"Dev","command":"x","icon":"play","runOnWorktreeCreate":true,"async":true,"runOnSettle":false,"stopOnSettle":false}""", new.toString())
    }

    /** T3 keeps a path's edge spaces (#47804, #47982): a folder called "quill " is asked for and picked as it is. */
    @Test
    fun `a folder whose name ends in a space`() {
        assertEquals("/srv/quill ", typedPath("/srv/quill "))
        assertEquals("", typedPath("  "))
        val asked = ArrayList<JsonObject>()
        val m = object : MachineCalls {
            override val environmentId = "e"
            override val name = "Box"
            override val online = MutableStateFlow(true)
            override val config = MutableStateFlow(JsonObject(emptyMap()))
            override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer {
                asked += payload
                return Answer.Given(Json.parseToJsonElement("""{"parentPath":"/srv/quill /","entries":[{"name":"src ","fullPath":"/srv/quill /src "}]}"""))
            }
            override fun follow(method: String, payload: JsonObject, again: Boolean) = emptyFlow<Told>()
            override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer = Answer.None
            override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = Answer.None
            override suspend fun fetch(resource: JsonObject, into: File) = false
        }
        val projects = Projects({ emptyList() }, MutableStateFlow(emptyList()), {}, Dispatchers.Unconfined)
        val long = "/srv/" + "a".repeat(600) + "/quill "
        val listing = runBlocking {
            projects.browse(m, "/srv/quill ")
            projects.browse(m, long)
        }
        assertEquals(JsonPrimitive("/srv/quill /"), asked[0]["partialPath"])
        assertEquals(JsonPrimitive("$long/"), asked[1]["partialPath"], "not cut at 512: T3 takes 4096")
        assertEquals("/srv/quill /", listing.parent)
        assertEquals(listOf("src " to "/srv/quill /src "), listing.folders)
        assertEquals("/srv/quill /src /plan", join("/srv/quill /src ", "plan"))
        assertEquals("/srv/quill /", parentOf("/srv/quill /src "))
    }
}
