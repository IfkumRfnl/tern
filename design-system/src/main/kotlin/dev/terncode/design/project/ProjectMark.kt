// The monogram and its colour follow T3 Code packages/shared/src/projectMonogram.ts and apps/mobile/src/lib/projectIcon.ts
// at a721f863 (MIT, see NOTICE), so a project has the same mark here as on the desktop. Scripts that join consonants
// (Devanagari conjuncts and the like) are not joined here.
package dev.terncode.design.project

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import java.text.Normalizer
import java.util.Locale

/**
 * How a project is shown: its favicon when the machine has one, else [emoji] or [text] on [color] (an index into
 * [ProjectColors]). [root] and [favicon] name the favicon on its machine.
 */
@Immutable
data class ProjectMark(
    val environmentId: String,
    val root: String,
    val favicon: String?,
    val text: String,
    val color: Int,
    val emoji: String? = null,
    /** The user chose this mark: no favicon is looked for. */
    val chosen: Boolean = false,
    /** T3's own place for threads without a project: drawn as [dev.terncode.design.icons.Icons.NoProject]. */
    val isScratch: Boolean = false,
) {
    companion object {
        /** [icon]: the project's `projectIcon`, as JSON, or null. */
        fun of(environmentId: String, title: String, root: String, favicon: String?, icon: Map<String, String>?): ProjectMark {
            val auto = ProjectMark(environmentId, root, favicon, monogram(title), colorOf(title))
            return when (icon?.get("kind")) {
                "emoji" -> icon["emoji"]?.takeIf { it.isNotBlank() }?.let { auto.copy(emoji = it, chosen = true) } ?: auto
                "monogram" -> auto.copy(text = icon["text"]?.takeIf { it.isNotBlank() } ?: auto.text, color = colorIndex(icon["color"]) ?: auto.color, chosen = true)
                // T3's mobile app draws a chosen icon as the monogram in that colour, but for the dashed bubble of scratch threads.
                "lucide" -> auto.copy(color = colorIndex(icon["color"]) ?: auto.color, chosen = true, isScratch = icon["name"] == SCRATCH)
                else -> auto
            }
        }

        /** The lucide name T3 gives the project of threads that have none. */
        const val SCRATCH = "message-square-dashed"

        val COLORS = listOf("gray", "red", "orange", "amber", "yellow", "lime", "green", "emerald", "teal", "cyan", "sky", "blue", "indigo", "violet", "purple", "fuchsia", "pink", "rose")

        fun colorIndex(name: String?): Int? = COLORS.indexOf(name).takeIf { it >= 0 }

        /** As T3's `projectMonogramColor`: the same name gets the same colour everywhere. */
        fun colorOf(name: String): Int {
            val seed = Normalizer.normalize(name, Normalizer.Form.NFKC).trim().lowercase(Locale.US).ifEmpty { "project" }
            var index = 0
            var i = 0
            while (i < seed.length) {
                val cp = seed.codePointAt(i)
                index = (index * 31 + cp) % COLORS.size
                i += Character.charCount(cp)
            }
            return index
        }

        private val WORD = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}\\p{M}]*")
        private val GLYPH = Regex("\\P{M}\\p{M}*")

        /** As T3's `projectMonogram`: two initials, or one ideograph. */
        fun monogram(name: String): String {
            val words = WORD.findAll(Normalizer.normalize(name, Normalizer.Form.NFKC).trim()).map { it.value }.toList()
            val first = words.firstOrNull() ?: return "PR"
            val glyphs = GLYPH.findAll(first).map { it.value }.toList()
            val head = glyphs.firstOrNull() ?: "P"
            if (isSingleScript(head)) return head
            val second = glyphs.drop(1).firstOrNull { g -> g.any(Char::isDigit) }
                ?: (if (words.size > 1) GLYPH.find(words.last())?.value else glyphs.lastOrNull())
                ?: head
            return initial(head) + initial(second)
        }

        private fun initial(glyph: String): String = GLYPH.find(glyph.uppercase(Locale.ROOT))?.value ?: glyph

        private fun isSingleScript(glyph: String): Boolean = when (Character.UnicodeScript.of(glyph.codePointAt(0))) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
            else -> false
        }
    }
}

/** T3's project colours, Tailwind's 500 of each, in [ProjectMark.COLORS] order. The fill is the colour at 15 %. */
object ProjectColors {
    private val all = longArrayOf(
        0xFF6B7280, 0xFFEF4444, 0xFFF97316, 0xFFF59E0B, 0xFFEAB308, 0xFF84CC16, 0xFF22C55E, 0xFF10B981, 0xFF14B8A6,
        0xFF06B6D4, 0xFF0EA5E9, 0xFF3B82F6, 0xFF6366F1, 0xFF8B5CF6, 0xFFA855F7, 0xFFD946EF, 0xFFEC4899, 0xFFF43F5E,
    ).map { Color(it) }

    fun ink(i: Int): Color = all[i.mod(all.size)]

    fun fill(i: Int): Color = ink(i).copy(alpha = 0.15f)
}
