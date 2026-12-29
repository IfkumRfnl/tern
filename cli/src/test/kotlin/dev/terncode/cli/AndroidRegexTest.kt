package dev.terncode.cli

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Android compiles regexes with ICU, which refuses a literal `{` or `}` that the desktop JVM lets through: the
 * formula pattern `\{([^{}]*)}` passed every test here and crashed the phone on the first thread with a formula.
 */
class AndroidRegexTest {
    private val root = File(checkNotNull(System.getProperty("tern.root")))

    @Test
    fun `no app regex has a bare brace`() {
        val bad = mutableListOf<String>()
        var seen = 0
        root.walkTopDown().onEnter { it.name !in setOf("build", ".git", ".t3ref", "test", ".gradle", "node_modules") }
            .filter { it.isFile && it.extension == "kt" && "${File.separator}main${File.separator}" in it.path }
            .forEach { file ->
                val text = file.readText()
                for (m in LITERAL.findAll(text)) {
                    val pattern = m.groups[1]?.value ?: unescape(m.groups[2]!!.value)
                    if ("\${" in pattern) continue
                    seen++
                    bareBrace(pattern)?.let { bad += "${file.relativeTo(root)}:${text.take(m.range.first).count { it == '\n' } + 1}: $pattern" }
                }
            }
        assertTrue(seen > 50) { "only $seen regexes found" }
        assertEquals(emptyList<String>(), bad)
    }

    @Test
    fun `the check tells a bare brace from a quantifier`() {
        assertEquals(10, bareBrace("\\{([^{}]*)}"))
        assertEquals(null, bareBrace("\\{([^{}]*)\\}[a-f0-9]{40}\\p{L}x{2,}"))
    }

    /** Where a `{` or `}` stands for itself without a backslash, outside a set; null where there is none. */
    private fun bareBrace(p: String): Int? {
        var i = 0
        var inSet = false
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> { i += if (i + 2 < p.length && p[i + 1] in "pPx" && p[i + 2] == '{') p.indexOf('}', i) - i + 1 else 2; continue }
                inSet -> if (c == ']') inSet = false
                c == '[' -> { inSet = true; if (p.getOrNull(i + 1) == '^') i++; if (p.getOrNull(i + 1) == ']') i++ }
                c == '{' -> QUANTIFIER.matchAt(p, i)?.let { i += it.value.length; continue } ?: return i
                c == '}' -> return i
            }
            i++
        }
        return null
    }

    private fun unescape(s: String) = Regex("\\\\(.)").replace(s) { it.groupValues[1] }

    private companion object {
        val QUANTIFIER = Regex("\\{\\d+(,\\d*)?\\}")
        val LITERAL = Regex("(?:Regex\\(|toRegex\\(|Pattern\\.compile\\()\\s*(?:\"\"\"(.*?)\"\"\"|\"((?:[^\"\\\\]|\\\\.)*)\")", RegexOption.DOT_MATCHES_ALL)
    }
}
