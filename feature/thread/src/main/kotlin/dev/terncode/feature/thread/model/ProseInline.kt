// Codex's text directives after T3 Code packages/shared/src/codexMarkdownDirectives.ts and codexFileCitations.ts
// (`resolveCodexFileCitationLink`, `citationLabel`) at 2fe9f932, MIT, see NOTICE. The formulas are Tern's own: Tern
// draws no TeX, so a formula shows in the code font with the letters and signs Unicode has for it.
package dev.terncode.feature.thread.model

/** A formula as a code span: `\alpha^2 \le \beta` as `α² ≤ β`; what has no sign stays as it was written. */
internal object Formulas {
    fun span(tex: String): String = code(unicode(tex.trim()))

    fun unicode(tex: String): String {
        var t = TEXT.replace(tex) { it.groupValues[1] }
        t = FRACTION.replace(t) { "${it.groupValues[1]}/${it.groupValues[2]}" }
        t = COMMAND.replace(t) { m -> SYMBOLS[m.groupValues[1]] ?: m.value }
        t = SUPER.replace(t) { m -> small(m.groupValues[1].ifEmpty { m.groupValues[2] }, SUPERS) ?: m.value }
        t = SUB.replace(t) { m -> small(m.groupValues[1].ifEmpty { m.groupValues[2] }, SUBS) ?: m.value }
        return t.replace(SPACING, " ").replace(BRACES, "$1")
    }

    private fun small(s: String, table: Map<Char, Char>): String? =
        if (s.isNotEmpty() && s.all { it in table }) s.map { table.getValue(it) }.joinToString("") else null

    /** A code span that holds [s] whatever backticks are in it. */
    fun code(s: String): String {
        val longest = Regex("`+").findAll(s).maxOfOrNull { it.value.length } ?: 0
        val ticks = "`".repeat(longest + 1)
        val pad = if (s.startsWith('`') || s.endsWith('`') || (s.startsWith(' ') && s.endsWith(' '))) " " else ""
        return "$ticks$pad$s$pad$ticks"
    }

    private val TEXT = Regex("\\\\(?:text|mathrm|mathbf|mathit|operatorname)\\{([^{}]*)\\}")
    private val FRACTION = Regex("\\\\frac\\{([^{}]*)\\}\\{([^{}]*)\\}")
    private val COMMAND = Regex("\\\\([A-Za-z]+)")
    private val SUPER = Regex("\\^(?:\\{([^{}]*)\\}|([0-9a-z+\\-=()]))")
    private val SUB = Regex("_(?:\\{([^{}]*)\\}|([0-9aeoxhklmnpst+\\-=()]))")
    private val SPACING = Regex("\\\\[,;:! ]|~")
    private val BRACES = Regex("\\{([^{}]*)\\}")
    private val SUPERS = "0123456789+-=()ni".zip("⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ⁿⁱ").toMap()
    private val SUBS = "0123456789+-=()aeoxhklmnpst".zip("₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎ₐₑₒₓₕₖₗₘₙₚₛₜ").toMap()
    private val SYMBOLS: Map<String, String> = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ",
        "eta" to "η", "theta" to "θ", "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "varphi" to "φ", "chi" to "χ",
        "psi" to "ψ", "omega" to "ω", "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π",
        "Sigma" to "Σ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω", "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±",
        "mp" to "∓", "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "neq" to "≠", "ne" to "≠", "approx" to "≈",
        "equiv" to "≡", "sim" to "∼", "propto" to "∝", "infty" to "∞", "to" to "→", "rightarrow" to "→", "leftarrow" to "←",
        "Rightarrow" to "⇒", "Leftarrow" to "⇐", "leftrightarrow" to "↔", "iff" to "⇔", "implies" to "⇒", "mapsto" to "↦",
        "sum" to "∑", "prod" to "∏", "int" to "∫", "partial" to "∂", "nabla" to "∇", "sqrt" to "√", "in" to "∈",
        "notin" to "∉", "subset" to "⊂", "subseteq" to "⊆", "supset" to "⊃", "cup" to "∪", "cap" to "∩", "emptyset" to "∅",
        "forall" to "∀", "exists" to "∃", "neg" to "¬", "land" to "∧", "lor" to "∨", "ldots" to "…", "cdots" to "⋯",
        "dots" to "…", "circ" to "∘", "deg" to "°", "prime" to "′", "langle" to "⟨", "rangle" to "⟩", "lfloor" to "⌊",
        "rfloor" to "⌋", "lceil" to "⌈", "rceil" to "⌉", "log" to "log", "ln" to "ln", "sin" to "sin", "cos" to "cos",
        "tan" to "tan", "exp" to "exp", "max" to "max", "min" to "min", "lim" to "lim", "left" to "", "right" to "",
        "quad" to " ", "qquad" to "  ",
    )
}

/** Codex's `:codex-file-citation{…}` and `:codex-followup[…]{…}`, as a link to the file and as their words. */
internal object Directives {
    /** The Markdown of the directive at [at] and where it ends; null where there is none, so it stays as written. */
    fun at(line: String, at: Int): Pair<String, Int>? {
        val m = DIRECTIVE.matchAt(line, at) ?: return null
        val name = m.groupValues[1]
        val label = m.groupValues[2]
        val attributes = attributes(m.groupValues[3])
        return when (name) {
            "codex-file-citation" -> citation(attributes)?.let { it to m.range.last + 1 }
            "codex-followup" -> if (attributes["prompt"].isNullOrBlank() || label.isBlank()) null else label to m.range.last + 1
            else -> null
        }
    }

    /** Codex's leaf `::artifact-template{…}` at the start of a line, as a link to use it ([ArtifactTemplates]). */
    fun template(line: String, at: Int): Pair<String, Int>? {
        val m = TEMPLATE.matchAt(line, at) ?: return null
        return ArtifactTemplates.markdown(attributes(m.groupValues[1]))?.let { it to m.range.last + 1 }
    }

    /** `resolveCodexFileCitationLink`: the file's name, to its path and first line. */
    private fun citation(attributes: Map<String, String?>): String? {
        val path = attributes["path"]?.takeIf { it.isNotBlank() } ?: return null
        val line = attributes["line_range_start"]?.trim()?.toLongOrNull()?.takeIf { it > 0 }
        val shown = if (path.startsWith("file:/", ignoreCase = true)) runCatching { java.net.URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrDefault(path) else path
        val normalized = shown.replace('\\', '/').trimEnd('/')
        val name = normalized.substringAfterLast('/').ifEmpty { normalized }.ifEmpty { "File" }
        val href = path.replace("<", "%3C").replace(">", "%3E").replace("\n", "%0A") + (line?.let { "#L$it" } ?: "")
        return "[${name.replace(LABEL_MARKUP, "\\\\$0")}](<$href>)"
    }

    /** `{path="a b" line_range_start=3 flag}`. */
    private fun attributes(raw: String): Map<String, String?> =
        ATTRIBUTE.findAll(raw).associate { m -> m.groupValues[1] to (m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value) }

    private val DIRECTIVE = Regex(":(codex-file-citation|codex-followup)(?![\\w-])(?:\\[([^\\]\\n]*)\\])?(?:\\{([^}\\n]*)\\})?")
    private val TEMPLATE = Regex("::artifact-template\\{([^}\\n]*)\\}")
    private val ATTRIBUTE = Regex("([A-Za-z_:][\\w.:-]*)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`}]+)))?")
    private val LABEL_MARKUP = Regex("[\\\\\\[\\]*_`~<&|$^]")
}
