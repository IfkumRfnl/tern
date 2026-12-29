// Ported from T3 Code packages/shared/src/composerContextReferences.ts (formatComposerContextReference,
// formatComposerContextHref, sanitizeComposerContextLabel, collectComposerContextReferences), apps/mobile/src/lib/
// composerContext.ts (environmentComposerContext, referencedComposerContext) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * How a message names what goes with it. T3's server shows the agent a context record only where the text names it
 * (`projectComposerContextForProvider`): `[label](t3-context://v1/<kind>/<id>)`.
 */
object ContextReferences {
    private const val PREFIX = "t3-context://v1/"
    private const val MOST_LABEL = 200
    private val LINK = Regex("!?\\[([^\\[\\]\\n]{0,512})]\\(" + Regex.escape(PREFIX) + "([^\\s)]{1,200})\\)")
    private val KIND = Regex("^[a-z][a-z0-9-]{0,39}$")
    private val ID = Regex("^[a-z0-9_-]{1,128}$", RegexOption.IGNORE_CASE)

    /** T3's `sanitizeComposerContextLabel`: no brackets, backslashes or line breaks, one space between words. */
    fun label(label: String, kind: String): String {
        val plain = label.replace(Regex("[\\[\\]\\\\\\r\\n]"), " ").replace(Regex("\\s+"), " ").trim()
        var end = minOf(MOST_LABEL, plain.length)
        if (end in 1 until plain.length && plain[end - 1].isHighSurrogate() && plain[end].isLowSurrogate()) end--
        return plain.take(end).ifEmpty { kind }
    }

    /** The reference that names a record in the text. */
    fun reference(kind: String, contextId: String, label: String): String =
        "${if (kind == "image") "!" else ""}[${label(label, kind)}]($PREFIX$kind/$contextId)"

    /** The record's own reference, or null for one that cannot be named. */
    fun reference(record: JsonObject): String? {
        val kind = record.str("kind")?.takeIf { KIND.matches(it) } ?: return null
        val id = record.str("contextId")?.takeIf { ID.matches(it) } ?: return null
        return reference(kind, id, record.str("label").orEmpty())
    }

    /** The ids the text names. */
    fun named(text: String): Set<String> = LINK.findAll(text).mapNotNullTo(LinkedHashSet()) { m ->
        m.groupValues[2].split('/').takeIf { it.size == 2 && KIND.matches(it[0]) && ID.matches(it[1]) }?.get(1)
    }

    /** T3's `environmentComposerContext`: another machine, for the agent to link or move to. */
    fun environment(environmentId: String, label: String): JsonObject = buildJsonObject {
        put("version", 1)
        put("kind", "environment")
        put("contextId", "environment_$environmentId")
        put("label", label(label, "environment"))
        put("environmentId", environmentId)
    }

    /**
     * What goes with [text]: the records it names, and the chips nobody named, whose references are then written before the
     * words so that the agent reads them. A record that was named in the text ([inline]) and is not any more is left out, as
     * T3's `referencedComposerContext` does.
     */
    fun bind(text: String, records: List<Pair<JsonObject, Boolean>>): Bound {
        val named = named(text)
        val sent = ArrayList<JsonObject>()
        val written = ArrayList<String>()
        for ((record, inline) in records) {
            val id = record.str("contextId")
            when {
                id != null && id in named -> sent += record
                inline -> Unit
                else -> reference(record)?.let {
                    sent += record
                    written += it
                }
            }
        }
        return Bound(sent, if (written.isEmpty()) "" else written.joinToString(" ") + if (text.isBlank()) "" else "\n\n")
    }

    /** [before] goes in front of the words. */
    class Bound(val records: List<JsonObject>, val before: String)

    private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
