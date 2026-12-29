package dev.terncode.live

import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.Mention
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OptionSelection
import dev.terncode.feature.composer.model.ProviderSwitch
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.sync.ServerCatalog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.Executor

class KeptTest {
    @TempDir
    lateinit var directory: Path

    private fun drafts() = Drafts(directory.toFile()).also { it.load() }

    @Test
    fun `a failed final rename leaves the previous file intact`() {
        val file = WholeFile(directory.resolve("draft").toFile())
        assertTrue(file.write { it.writeUTF("previous") })
        assertFalse(file.write {
            it.writeUTF("next")
            // The staged file goes away before the final rename.
            if (!directory.resolve("draft.new").toFile().delete()) throw java.io.IOException("staged file in use")
        })
        assertEquals("previous", file.read { it.readUTF() })
    }

    @Test
    fun `a draft is there after the process has died`() {
        val long = "line\n\"quoted\" 😀 ".repeat(9_000)
        drafts().apply {
            save("a/1", Draft(long, listOf(Mention("@x", "[x](y)"))))
            save("a/2", Draft("two"))
            flush()
        }
        assertEquals(Draft(long, listOf(Mention("@x", "[x](y)"))), drafts()["a/1"])
        assertEquals("two", drafts()["a/2"].text)
        assertEquals(Draft(), drafts()["a/3"])
    }

    @Test
    fun `an emptied draft is gone, a little later`() {
        val d = drafts()
        d.save("a/1", Draft("one"))
        d.flush()
        d.save("a/1", Draft())
        d.flush()
        assertEquals(Draft(), d["a/1"])
        assertEquals("one", drafts()["a/1"].text, "not yet from the disk: it may be on its way")
        Thread.sleep(1_300)
        d.flush()
        assertEquals(Draft(), drafts()["a/1"])
    }

    @Test
    fun `a message that is being handed over stays on the disk until the outbox has it`() {
        val d = drafts()
        d.save("a/1", Draft("precious"))
        d.flush()
        d.save("a/1", Draft())
        val token = d.hold("a/1", Draft("precious"))
        Thread.sleep(1_300)
        d.flush()
        assertEquals("precious", drafts()["a/1"].text, "the process could die now")
        d.sent("a/1", token)
        d.flush()
        assertEquals(Draft(), drafts()["a/1"])
    }

    @Test
    fun `what is typed while a message is on its way is not dropped with it`() {
        val d = drafts()
        d.save("a/1", Draft("first"))
        d.flush()
        d.save("a/1", Draft())
        val token = d.hold("a/1", Draft("first"))
        d.save("a/1", Draft("second"))
        d.sent("a/1", token)
        d.flush()
        assertEquals("second", drafts()["a/1"].text)
    }

    @Test
    fun `damaged and half-written files are as if they were not there`() {
        drafts().apply { save("a/1", Draft("one")); flush() }
        val file = directory.toFile().listFiles()!!.single()
        val whole = file.readBytes()
        for (cut in listOf(0, 1, 4, 9, whole.size - 1)) {
            file.writeBytes(whole.copyOf(cut))
            assertEquals(Draft(), drafts()["a/1"], "$cut bytes")
        }
        file.writeBytes(ByteArray(64) { -1 })
        assertEquals(Draft(), drafts()["a/1"])
        // A length that no text has: it must not be asked of the memory.
        file.writeBytes(byteArrayOf(0, 0, 0, 1, 127, -1, -1, -1) + ByteArray(64))
        assertEquals(Draft(), drafts()["a/1"])
        File(file.path + ".new").writeBytes(whole)
        assertEquals(Draft(), drafts()["a/1"])
    }

    @Test
    fun `the start file`() {
        val file = StartFile(directory.toFile())
        assertEquals(emptyList<KnownMachine>(), file.read())
        val all = listOf(KnownMachine("a", "Sandbox", 0), KnownMachine("b", "Other", 1, shown = false))
        file.write(all)
        assertEquals(all, StartFile(directory.toFile()).read())
        File(directory.toFile(), "start").writeBytes(byteArrayOf(0, 0, 0, 1, 127, 0, 0, 0))
        assertEquals(emptyList<KnownMachine>(), StartFile(directory.toFile()).read())
    }

    private val now = Executor { it.run() }

    private fun catalogOf(vararg stars: String) = ServerCatalog.EMPTY.after(
        ServerCatalog.parse("""{"type":"settingsUpdated","payload":{"settings":{"favorites":[${stars.joinToString(",") { """{"provider":"p","model":"$it"}""" }}]}}}"""),
    )

    @Test
    fun `favourites are one list, the last one first, with those of every machine`() {
        val (a, b, c, d) = listOf("a", "b", "c", "d").map { ModelKey("p", it) }
        val machines = mapOf("env" to ServerCatalog.EMPTY, "two" to catalogOf("d"))
        val all = Choices(directory.toFile(), now) { machines }
        fun favorites(of: Choices) = of.models("env", ServerCatalog.EMPTY, ProviderSwitch.Free).favorites
        assertEquals(listOf(d), favorites(all))
        all.star(a, true)
        all.star(b, true)
        assertEquals(listOf(b, a, d), favorites(all))
        all.star(a, true)
        all.star(d, false)
        all.star(c, true)
        assertEquals(listOf(c, a, b), favorites(all))
        assertEquals(listOf(c, a, b), favorites(Choices(directory.toFile(), now) { machines }.also { it.load() }))
    }

    @Test
    fun `when every machine was told of a star, they decide`() {
        val (a, b) = listOf("a", "b").map { ModelKey("p", it) }
        var machines = mapOf("one" to catalogOf(), "two" to catalogOf())
        val all = Choices(directory.toFile(), now) { machines }
        fun favorites() = all.models("one", machines.getValue("one"), ProviderSwitch.Free).favorites
        all.star(a, true)
        all.star(b, true)
        all.told("one", mapOf(a to true, b to false))
        assertEquals(mapOf(b to true), all.untold("one"), "another word than the last one is not told")
        machines = mapOf("one" to catalogOf("a"), "two" to catalogOf())
        assertEquals(listOf(b, a), favorites(), "the second machine does not know yet")
        all.told("one", mapOf(b to true))
        all.told("two", mapOf(a to true, b to true))
        assertEquals(listOf(a), favorites())
        assertEquals(listOf(a), Choices(directory.toFile(), now) { machines }.also { it.load() }.models("one", machines.getValue("one"), ProviderSwitch.Free).favorites)
    }

    @Test
    fun `stars that were kept per machine are for all`() {
        WholeFile(File(directory.toFile(), "choices")).write { it.text("""{"env":{"recents":[],"stars":[{"provider":"p","model":"a","on":true},{"provider":"p","model":"b","on":false}],"hidden":[]}}""") }
        val c = Choices(directory.toFile(), now) { mapOf("env" to catalogOf("b")) }.also { it.load() }
        assertEquals(listOf(ModelKey("p", "a")), c.models("other", ServerCatalog.EMPTY, ProviderSwitch.Free).favorites)
    }

    @Test
    fun `choices are kept per machine and laid over what the machine says`() {
        val fast = ModelKey("ternFake", "tern-fast")
        val deep = ModelKey("ternFake", "tern-deep")
        val server = ServerCatalog.EMPTY.after(ServerCatalog.parse(PlayedMachine.CONFIG)).after(
            ServerCatalog.parse("""{"type":"settingsUpdated","payload":{"settings":{"favorites":[{"provider":"ternFake","model":"tern-fast"}],"providerModelPreferences":{"ternFake":{"hiddenModels":["tern-deep"]}}}}}"""),
        )
        val c = Choices(directory.toFile(), now)
        c.load()
        fun models(of: Choices, id: String = "env") = of.models(id, server, ProviderSwitch.Free)
        assertEquals(listOf(fast), models(c).favorites)
        assertEquals(setOf(deep), models(c).hidden)
        c.star(fast, false)
        c.star(deep, true)
        c.hide("env", deep, false)
        c.recents("env", listOf(ModelSelection("ternFake", "tern-deep", listOf(OptionSelection("effort", "high")))))
        c.default("env", RunSettings(ModelSelection("ternFake", "tern-deep"), Access.Ask))
        val again = Choices(directory.toFile(), now).also { it.load() }
        for (x in listOf(c, again)) {
            assertEquals(listOf(deep), models(x).favorites)
            assertEquals(emptySet<ModelKey>(), models(x).hidden)
            assertEquals("high", (models(x).recents.single().options.single().value as dev.terncode.feature.composer.model.OptionValue.Text).value)
            assertEquals(RunSettings(ModelSelection("ternFake", "tern-deep"), Access.Ask), x.defaults("env", server))
            assertEquals(listOf(deep), models(x, "other").favorites, "they are for every machine")
        }
        // A default that the machine does not offer any more is not used.
        val less = server.after(ServerCatalog.parse("""{"type":"providerStatuses","payload":{"providers":[{"instanceId":"ternFake","driver":"d","enabled":true,"models":[{"slug":"tern-fast","name":"F"}]}]}}"""))
        assertEquals("tern-fast", again.defaults("env", less).model.model)
    }
}
