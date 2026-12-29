// Finding a branch by what is typed, ported from T3 Code packages/shared/src/git.ts (sanitizeNewRefName, refSearchMatcher)
// at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.git

import dev.terncode.calls.foldSearchText
import java.text.Normalizer
import java.util.Locale

/** A ref holds no spaces, so `feature login` looks for `feature-login`. */
internal fun branchQuery(typed: String): String = typed.trim { it in SPACES }.replace(Regex("[ \\t\\n\\r\\u000c\\u000b]+"), "-")

/** Accents need not be typed; letters that are only begun (`\ud558` of `\ud55c`) are found too. */
internal fun branchMatches(name: String, query: String): Boolean {
    fun low(s: String) = s.lowercase(Locale.ROOT).replace('\u03c2', '\u03c3')
    fun open(s: String) = low(Normalizer.normalize(s, Normalizer.Form.NFD))
    return query.isEmpty() || low(name).contains(low(query)) || foldSearchText(name).contains(foldSearchText(query)) || open(name).contains(open(query))
}

private const val SPACES = " \t\n\r\u000c\u000b"
