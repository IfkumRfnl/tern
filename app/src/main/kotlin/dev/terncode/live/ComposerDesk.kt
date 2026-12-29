// Reading a skill's instructions is ported from T3 Code packages/client-runtime/src/providerSkills.ts (providerSkillInstructions) and
// packages/shared/src/markdownFrontmatter.ts, a secret of a message from apps/mobile/src/features/threads/ComposerAddSecretSheet.tsx and
// packages/client-runtime/src/secretRequest.ts, all at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.at
import dev.terncode.calls.fields
import dev.terncode.calls.flag
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.feature.composer.model.SecretFrom
import dev.terncode.feature.composer.model.SecretGiven
import dev.terncode.feature.composer.model.SecretKept
import dev.terncode.feature.composer.model.SecretRoom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What a composer asks its machine for and waits on: the words of a skill, a place for a secret. Told on the main thread. */
internal class ComposerDesk(private val backend: Backend) : AutoCloseable {
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }

    fun skill(environmentId: String, folder: String?, path: String, done: (String?) -> Unit) {
        if (folder.isNullOrEmpty() || path.isEmpty()) return done(null)
        scope.launch {
            val words = withContext(Dispatchers.Default) {
                val answer = backend.calls(environmentId).ask("projects.readFile", buildJsonObject {
                    put("cwd", folder)
                    put("relativePath", path)
                }, SKILL_MILLIS)
                (answer as? Answer.Given)?.value?.let(::instructions)
            }
            done(words)
        }
    }

    /** Null where the machine cannot keep a secret out of the chat, or this phone may not ask it to. */
    fun room(environmentId: String): SecretRoom? {
        val calls = backend.calls(environmentId)
        val config = calls.config.value
        if (!config.flag("pastedSecretFiles") || !calls.grants.value.may(KEEP)) return null
        val reads = config.at("featureFlags").flag("secretProviders") && config.flag("pastedSecretReferences") && calls.grants.value.grants("providers:manage")
        if (!reads) return PLAIN
        return SecretRoom(config.at("settings", "secretProviders").fields.mapNotNull { (id, p) ->
            if (p.text("kind") == "one_password") SecretFrom(id, p.words("label").ifEmpty { "1Password" }, "op://vault/item/field") else null
        })
    }

    /** The secret is in this call only: not in a log, not in the outbox, not on the phone's disk. */
    fun keep(environmentId: String, threadId: String, secret: SecretGiven, done: (SecretKept) -> Unit) {
        scope.launch {
            val answer = backend.calls(environmentId).ask(KEEP, buildJsonObject {
                put("threadId", threadId)
                val from = secret.from
                if (from == null) put("value", secret.value) else putJsonObject("reference") {
                    put("provider", from)
                    put("reference", secret.reference)
                }
            })
            val file = (answer as? Answer.Given)?.value?.text("file")?.ifEmpty { null }
            // The machine's own words only where they are about the reference, and not about what was typed.
            val why = (answer as? Answer.Refused)?.takeIf { secret.from != null && it.tag in SAID }?.words?.trim()?.ifEmpty { null }
            done(SecretKept(file, if (file != null) "" else why ?: "Could not save the secret. Try again."))
        }
    }

    override fun close() {
        scope.cancel()
    }

    companion object {
        private const val KEEP = "secrets.storePasted"
        private const val SKILL_MILLIS = 15_000L
        private val PLAIN = SecretRoom()
        private val SAID = setOf("SecretRequestError", "EnvironmentAuthorizationError")
        private val EDGE = Regex("[ \\t]*")

        /** Null when the file is not there whole, or says nothing but its own description. */
        fun instructions(file: JsonElement): String? {
            if (file.maybe("exists") == false || file.flag("truncated")) return null
            return withoutFrontmatter(file.words("contents")).trim().ifEmpty { null }
        }

        private fun withoutFrontmatter(text: String): String {
            val lines = text.removePrefix("\uFEFF").split("\r\n", "\n", "\r")
            fun isEdge(line: String, vararg marks: String) = marks.any { line.startsWith(it) && EDGE.matches(line.substring(it.length)) }
            if (!isEdge(lines.first(), "---")) return text.removePrefix("\uFEFF")
            val end = (1 until lines.size).firstOrNull { isEdge(lines[it], "---", "...") } ?: return text.removePrefix("\uFEFF")
            return lines.drop(end + 1).joinToString("\n")
        }
    }
}
