package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.items
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.words
import dev.terncode.feature.cards.CardAnswer
import dev.terncode.feature.cards.SecretField
import dev.terncode.feature.cards.SecretSource
import dev.terncode.feature.cards.ThreadCard
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.model.LinkRequestItem
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.SecretRequestItem
import dev.terncode.protocol.model.TurnItem
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** What the agent of one thread asks that only the user has: a secret, or a link to another machine. Nothing of it is kept here. */
internal class AskCards(private val backend: Backend, private val key: ThreadKey) {
    /** Null for what is no such request, or is answered. */
    fun cardOf(item: TurnItem): ThreadCard? = when (item) {
        is SecretRequestItem -> if (item.secretStatus == "pending") secret(item) else null
        is LinkRequestItem -> if (item.linkStatus == "pending") ThreadCard.Link(item.id, "Link ${item.label ?: item.url ?: "a machine"}?", item.reason, item.hint.orEmpty(), item.environmentId.orEmpty(), item.url.orEmpty(), item.requestedAccess.orEmpty()) else null
        else -> null
    }

    private fun secret(item: SecretRequestItem): ThreadCard {
        val fields = item.fields.read().items.map { f -> SecretField(f.words("name"), f.words("label"), f.words("placeholder"), f.maybe("secret") != false, f.flag("optional")) }
        val one = SecretField("", item.label, item.placeholder ?: "Paste the secret", true)
        val link = SecretWords.link(item.url, item.reason)
        return ThreadCard.Secret(item.id, item.label, item.reason, link, fields.ifEmpty { listOf(one) }, SecretWords.note(item.delivery, fields.isNotEmpty()), if (fields.isEmpty()) sources() else emptyList())
    }

    /** Where a reference can be read from, as the machine is set up. */
    private fun sources(): List<SecretSource> {
        val calls = backend.calls(key.environmentId)
        val config = calls.config.value
        if (!config.at("featureFlags").flag("secretProviders") || !config.flag("secretRequestReferences") || !calls.grants.value.grants("providers:manage")) return emptyList()
        val all = backend.catalog(key.environmentId).setting("secretProviders") ?: return emptyList()
        return (all as? JsonObject).orEmpty().mapNotNull { (id, p) ->
            if (p.text("kind") == "one_password") SecretSource(id, p.words("label").ifEmpty { "1Password" }, "op://vault/item/field") else null
        }
    }

    /** Null when the machine took it, else what the user is told. */
    suspend fun answer(card: ThreadCard, answer: CardAnswer): String? {
        val calls = backend.calls(key.environmentId)
        suspend fun secret(body: JsonObjectBuilder.() -> Unit) = calls.ask("secrets.answerRequest", of(card) { putJsonObject("answer", body) }).secretTrouble(calls.name)
        suspend fun link(body: JsonObjectBuilder.() -> Unit) = calls.ask("peerLinks.answerRequest", of(card) { putJsonObject("answer", body) }, LINK_MILLIS).trouble(calls.name)
        return when (answer) {
            is CardAnswer.Secret -> secret {
                put("type", "save")
                val one = answer.values[""]
                if (one != null) put("secret", one) else putJsonObject("values") { answer.values.forEach { (k, v) -> put(k, v) } }
            }
            is CardAnswer.Reference -> secret {
                put("type", "reference")
                putJsonObject("reference") {
                    put("provider", answer.source)
                    put("reference", answer.reference)
                }
            }
            is CardAnswer.Link -> link {
                put("type", "link")
                if (answer.environmentId.isNotEmpty()) {
                    put("environmentId", answer.environmentId)
                    put("label", answer.label)
                }
                putJsonArray("urls") { answer.urls.forEach { add(JsonPrimitive(it)) } }
                put("access", answer.access)
                put("pairingCode", answer.code)
            }
            is CardAnswer.Linked -> link {
                put("type", "use-existing")
                put("environmentId", answer.environmentId)
            }
            CardAnswer.Decline -> if (card is ThreadCard.Secret) secret { put("type", "decline") } else link { put("type", "decline") }
            else -> null
        }
    }

    private fun of(card: ThreadCard, body: JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("threadId", key.threadId)
        put("turnItemId", card.id)
        body()
    }

    /** Only what the machine says of the request itself: an error of the transport could carry what was typed. */
    private fun Answer.secretTrouble(machine: String): String? = when (this) {
        is Answer.Given -> null
        is Answer.Refused -> if (tag == "SecretRequestError" || tag == "EnvironmentAuthorizationError") words else "It could not be answered. Try again"
        Answer.None -> "$machine did not answer"
    }

    private fun RawJson?.read(): JsonElement? = this?.let { runCatching { it.parse() }.getOrNull() }

    private companion object {
        const val LINK_MILLIS = 60_000L
    }
}
