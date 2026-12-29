// Ported from T3 Code apps/mobile/src/lib/modelOptions.test.ts ("project-aware enablement", "managed provider policy")
// at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer

import dev.terncode.feature.composer.sync.ModelRules
import dev.terncode.feature.composer.sync.ServerCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ModelRulesTest {
    private fun provider(id: String, driver: String, model: String, name: String? = null) =
        """{"instanceId":"$id","driver":"$driver",${name?.let { "\"displayName\":\"$it\"," }.orEmpty()}"enabled":true,"installed":true,"status":"ready","auth":{"status":"authenticated"},"models":[{"slug":"$model","name":"$model"}],"slashCommands":[],"skills":[]}"""

    private fun catalog(providers: List<String>, settings: String = "{}", policy: String? = null): ServerCatalog =
        ServerCatalog.parse("""{"type":"snapshot","config":{"providers":[${providers.joinToString(",")}],"settings":$settings${policy?.let { ",\"managedPolicy\":$it" }.orEmpty()}}}""").let { ServerCatalog.EMPTY.after(it) }

    @Test
    fun `refuses and hides a model the project turned off`() {
        val settings = """{"providerInstances":{"codex_work":{"driver":"codex","enabled":true}},"projectSettingsOverrides":{"project-a":{"providerInstances":{"codex_work":{"enabled":false}}}}}"""
        val server = catalog(listOf(provider("codex_work", "codex", "model-a", "Codex Work")), settings)
        assertEquals("Model turned off for this project. Turn it back on from web or desktop, or choose another model.", ModelRules.refusal(server.whole, "codex_work", "project-a"))
        assertNull(ModelRules.refusal(server.whole, "codex_work", null))
        assertEquals(emptyList<Any>(), ModelRules.forProject(server.catalog, server.whole, "project-a").models)
        assertEquals(1, ModelRules.forProject(server.catalog, server.whole, "project-b").models.size)
    }

    @Test
    fun `refuses a provider that is off for the whole machine, also one that is off until it is asked for`() {
        val off = """{"providerInstances":{"codex":{"driver":"codex","enabled":false}}}"""
        val server = catalog(listOf(provider("codex", "codex", "a"), provider("kiro", "kiro", "b"), provider("claudeAgent", "claudeAgent", "c")), off)
        assertEquals(listOf(true, true, false), listOf("codex", "kiro", "claudeAgent").map { ModelRules.refusal(server.whole, it, null) != null })
        val on = catalog(listOf(provider("kiro", "kiro", "b")), """{"providerInstances":{"kiro":{"driver":"kiro","enabled":true}}}""")
        assertNull(ModelRules.refusal(on.whole, "kiro", null))
        assertNull(ModelRules.refusal(on.whole, "gone", null))
    }

    @Test
    fun `leaves drivers the policy does not allow out, with the policy's reason`() {
        val policy = """{"organization":"Example Corp","lockedSettings":[],"limits":{"providers":{"allowedDrivers":["codex"]}}}"""
        val server = catalog(listOf(provider("codex", "codex", "gpt-5.6-sol"), provider("claudeAgent", "claudeAgent", "claude-sonnet-5")), policy = policy)
        assertEquals(listOf("codex"), ModelRules.forProject(server.catalog, server.whole, null).instances.map { it.id })
        assertEquals("Example Corp's policy does not allow the Claude provider. Choose another model.", ModelRules.refusal(server.whole, "claudeAgent", null))
        val noName = Json.parseToJsonElement(policy).jsonObject.let { JsonObject(it - "organization") }
        assertEquals(false, ModelRules.driverAllowed(noName, "claudeAgent"))
        assertEquals(true, ModelRules.driverAllowed(null, "claudeAgent"))
    }
}
