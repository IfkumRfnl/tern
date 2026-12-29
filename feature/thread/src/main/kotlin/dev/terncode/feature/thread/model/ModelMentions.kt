// Ported from T3 Code packages/client-runtime/src/composerModelMentions.ts (collectComposerModelMentions,
// composerModelMentionsToPlainText) at 02b153c6c (MIT, see NOTICE).
package dev.terncode.feature.thread.model

/** `model:<instance>/<model>`, as the agent reads it. */
internal object ModelMentions {
    private const val PREFIX = "model:"
    private val MENTION = Regex("(?<![^\\s,(\\[\"'“‘])model:([a-zA-Z][a-zA-Z0-9_-]*)/([^\\s,\"'”]+)")

    fun may(text: String) = PREFIX in text

    /** Each model by its name, for one line of plain words; one that [name] does not know stays as it was written. */
    fun plain(text: String, name: (instance: String, model: String) -> String?): String {
        val out = StringBuilder(text.length)
        var at = 0
        for (m in MENTION.findAll(text)) {
            val model = trimmed(m.groupValues[2]).ifEmpty { null } ?: continue
            val label = name(m.groupValues[1], model) ?: continue
            out.append(text, at, m.range.first).append(label)
            at = m.range.first + PREFIX.length + m.groupValues[1].length + 1 + model.length
        }
        return out.append(text, at, text.length).toString()
    }

    /** `foo(bar)` keeps its brackets; those of the sentence around it, and what ends the sentence, are not of the name. */
    private fun trimmed(slug: String): String {
        var end = slug.length
        val open = ArrayList<Char>()
        for (i in slug.indices) {
            val c = slug[i]
            if (c == '(' || c == '[') open += c
            else if ((c == ')' && open.removeLastOrNull() != '(') || (c == ']' && open.removeLastOrNull() != '[')) {
                end = i
                break
            }
        }
        while (end > 0 && slug[end - 1] in ".;:!?’") end--
        return slug.substring(0, end).removeSuffix("’s")
    }
}
