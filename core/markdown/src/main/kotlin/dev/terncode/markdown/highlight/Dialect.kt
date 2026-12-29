package dev.terncode.markdown.highlight

/** A language that [CLike] reads: its words, and what else differs. */
internal class Dialect(private val family: Family, val words: Words) {
    enum class Family { KOTLIN, JAVA, SCRIPT, RUST, GO, C }
    enum class Backtick { NONE, TEMPLATE, RAW, NAME }

    val script: Boolean = family == Family.SCRIPT
    val rust: Boolean = family == Family.RUST
    val preprocessor: Boolean = family == Family.C
    val nestedComments: Boolean = family == Family.KOTLIN || rust

    /** What a `"` begins: a string with `$`, a text block when there are three, or neither. */
    val templates: Boolean = family == Family.KOTLIN
    val textBlocks: Boolean = family == Family.KOTLIN || family == Family.JAVA
    val annotations: Boolean = textBlocks || script

    /** A backtick begins a template (JavaScript), a raw string (Go), or a quoted name (Kotlin). */
    val backtick: Backtick = when (family) {
        Family.SCRIPT -> Backtick.TEMPLATE
        Family.GO -> Backtick.RAW
        Family.KOTLIN -> Backtick.NAME
        else -> Backtick.NONE
    }
}
