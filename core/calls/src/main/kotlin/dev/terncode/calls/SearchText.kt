// Search that finds names typed without their accents, ported from T3 Code packages/shared/src/path.ts (foldLatinDiacritics,
// foldLatinLowercase, foldSearchText) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.calls

import java.text.Normalizer
import java.util.Locale

private val Whole = mapOf(
    'ß' to "ss", 'đ' to "d", 'ð' to "d", 'ł' to "l", 'ø' to "o", 'æ' to "ae", 'œ' to "oe", 'þ' to "th", 'ħ' to "h", 'ı' to "i",
    'ĸ' to "q", 'ŋ' to "n", 'ŧ' to "t", 'ŀ' to "l", 'ŉ' to "n",
)
private val Accented = Regex("\\p{script=Latin}\\p{M}*")
private val Marks = Regex("[\\u0300-\\u036f]")

/** Lower case, accented Latin letters bare, marks of other scripts as they are; a final sigma is as any, a curly apostrophe is a straight one. */
fun foldSearchText(text: String): String {
    val low = text.lowercase(Locale.ROOT)
    if (low.all { it.code < 0x80 }) return low
    return Accented.replace(Normalizer.normalize(low, Normalizer.Form.NFC)) { m ->
        if (m.value.all { it.code < 0x80 }) return@replace m.value
        val whole = m.value.map { Whole[it] ?: it.toString() }.joinToString("")
        Marks.replace(Normalizer.normalize(whole, Normalizer.Form.NFKD), "")
    }.replace('ς', 'σ').replace('\u2018', '\'').replace('\u2019', '\'')
}
