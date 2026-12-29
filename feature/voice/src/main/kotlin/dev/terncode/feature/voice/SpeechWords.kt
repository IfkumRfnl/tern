// Follows T3 Code packages/client-runtime/src/readAloud.ts (createTimedWords, wordIndexAt, estimateWordTimings) and
// packages/contracts/src/readAloud.ts (SpeechSynthesisTimings) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import dev.terncode.calls.double
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.long
import kotlinx.serialization.json.JsonObject

/** When each word of [text] is heard in the speech made of it, as a machine tells it bit by bit. One thread. */
internal class SpeechWords(private val text: String) {
    private class Word(val from: Int, val to: Int, val seconds: Double)

    private var all = ArrayList<Word>()
    private var isGuess = false

    /** How many the machine has told. */
    var size = 0
        private set

    /** One answer of `synthesis/timings`; true when it was the last. Where the machine knows no words, they are spread over its length. */
    fun add(told: JsonObject): Boolean {
        for (w in told.list("words")) {
            size++
            val from = w.long("start")?.toInt() ?: continue
            val to = w.long("end")?.toInt() ?: continue
            if (from in 0..to && to <= text.length) all += Word(from, to, w.double("startSeconds") ?: continue)
        }
        val isLast = told.flag("done")
        val seconds = told.double("durationSeconds") ?: 0.0
        if (isLast && all.isEmpty() && seconds > 0) guess(seconds)
        return isLast
    }

    private fun guess(seconds: Double) {
        isGuess = true
        val words = WORD.findAll(text).toList()
        fun weight(w: String) = w.length + 1 + if (w.last() in ".!?。！？") 4 else if (w.last() in ",;:，、；：") 2 else 0
        val whole = words.sumOf { weight(it.value) }
        var before = 0
        for (w in words) {
            all += Word(w.range.first, w.range.last + 1, seconds * before / whole)
            before += weight(w.value)
        }
    }

    /** The last word that has begun at [seconds], or -1. */
    fun indexAt(seconds: Double): Int {
        var low = 0
        var high = all.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (all[middle].seconds <= seconds + EARLY) low = middle + 1 else high = middle - 1
        }
        return high
    }

    fun startOf(i: Int) = all[i].from
    fun endOf(i: Int) = all[i].to
    fun secondsOf(i: Int): Double? = all.getOrNull(i)?.seconds

    /** When the word at [at] begins; null while that is not known, and where it was only guessed, as speech would be skipped or said twice. */
    fun secondsAt(at: Int): Double? {
        if (isGuess) return null
        val word = all.firstOrNull { it.to > at } ?: return null
        return word.seconds.takeIf { word.from >= SpokenReply.wordAt(text, at).first }
    }

    private companion object {
        /** A word that begins this much later counts as begun: speech that is opened at a word may start a little before it. */
        const val EARLY = 0.06
        val WORD = Regex("\\S+")
    }
}
