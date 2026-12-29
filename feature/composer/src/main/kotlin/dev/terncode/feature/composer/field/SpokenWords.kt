// Where dictated words get a space is ported from T3 Code packages/client-runtime/src/voice-input/controller.ts
// (resolveTranscriptCommit) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.composer.field

/** How a transcript stands beside the words that are there. */
internal object SpokenWords {
    private const val SCRIPTS = "\\p{script=Latin}\\p{script=Cyrillic}\\p{script=Greek}\\p{script=Hebrew}\\p{script=Hangul}\\p{script=Bengali}\\p{script=Devanagari}\\p{script=Arabic}"
    private const val STOPS = "[.!?,:;)\\]\\}'\"।॥؟،؛۔]"

    // No language is told: words of scripts that part them get a space, Chinese and Japanese ones do not.
    private val LeftEdge = Regex("(?:(?![\\p{M}\\p{Pd}])[${SCRIPTS}0-9]\\p{M}*|$STOPS)$")
    private val RightEdge = Regex("^(?:[(\\[\\{'\"]|(?!\\p{P})[${SCRIPTS}0-9])")
    private val Begins = Regex("^(?!\\p{P})[$SCRIPTS\\p{N}]")
    private val Ends = Regex("(?![\\p{M}\\p{Pd}])[$SCRIPTS\\p{N}]\\p{M}*$")

    // A mark closes when it hugs the text before it and opens when it hugs the text after it.
    private val Closes = Regex("[^\\s\\p{Ps}\\p{Pi}](?:[“”«»‹›…]|[\\u00A0\\u202F][»›])$")
    private val Opens = Regex("^(?:[“”«»‹›„]|[«‹][\\u00A0\\u202F])[\\p{L}\\p{N}]")
    private const val NEAR = 8

    /** [words] with the spaces they need between [before] and [after]. */
    fun fitted(words: String, before: String, after: String): String {
        val left = before.takeLast(NEAR)
        val right = after.take(NEAR)
        val spaceBefore = Begins.containsMatchIn(words) && (LeftEdge.containsMatchIn(left) || Closes.containsMatchIn(left)) && (right.isEmpty() || right[0].isWhitespace())
        val spaceAfter = Ends.containsMatchIn(words) && (RightEdge.containsMatchIn(right) || Opens.containsMatchIn(right)) && (left.isEmpty() || left.last().isWhitespace())
        return (if (spaceBefore) " " else "") + words + (if (spaceAfter) " " else "")
    }
}
