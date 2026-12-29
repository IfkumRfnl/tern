package dev.terncode.design

import java.io.File
import kotlin.math.roundToInt

/** Reads the approved prototype's style sheets. Tests compare the tokens with these files, not with copies of them. */
internal object Css {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "design/prototype/src/tokens.css").exists() }

    fun source(name: String): String = File(root, "design/prototype/src/$name").readText()

    fun vars(name: String): Map<String, String> = Regex("""--([\w-]+):([^;]+);""").findAll(source(name).withoutComments())
        .associate { it.groupValues[1] to it.groupValues[2].trim() }

    private fun String.withoutComments() = replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")

    /** `#RRGGBB` or `rgba(r,g,b,a)` as ARGB. */
    fun color(value: String): Long {
        if (value.startsWith("#")) return 0xFF000000 or value.drop(1).toLong(16)
        val (r, g, b, a) = Regex("""rgba\((.*)\)""").matchEntire(value)!!.groupValues[1].split(",").map { it.trim() }
        return ((a.toDouble() * 255).roundToInt().toLong() shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    }

    /** The declarations of one rule. */
    fun rule(sheet: String, selector: String): Map<String, String> {
        val at = source(sheet).withoutComments()
        val body = Regex("""(?:^|[}\n])\s*${Regex.escape(selector)}\{([^}]*)\}""").find(at)?.groupValues?.get(1)
            ?: error("no rule $selector in $sheet")
        return body.split(";").filter { ':' in it }.associate { it.substringBefore(":").trim() to it.substringAfter(":").trim() }
    }

    /** The first number in a value: `calc(22px*var(--fs))` is 22. */
    fun px(value: String): Float = Regex("""-?\d*\.?\d+""").find(value)!!.value.toFloat()
}
