// Ported from T3 Code packages/client-runtime/src/work-log/commandLabel.ts at 2fe9f932 (`commandDisplayText`,
// `withVisibleControlCharacters`, `withoutShellWrapper`, `windowsShellScriptIndex`, `shellCommandArgumentIndex`, the
// PowerShell parameter table, `tokenizeShellCommand` and `withoutShellLineContinuations`), MIT, see NOTICE. The
// splitting of a command line in its first command and the rest is reduced to the question whether there is a rest.
package dev.terncode.feature.thread.model

/** What a command row shows of a command: the script inside `bash -lc '…'`, `pwsh -Command "…"` or `cmd /c "…"`. */
internal object CommandLabel {
    /** `commandDisplayText`: without the shell that only starts it, control characters as their pictures (ESC as ␛). */
    fun display(command: String): String = visible(withoutWrapper(command))

    /** Tab, newline and carriage return stay: they lay out as white space. */
    fun visible(text: String): String {
        if (text.none { isControl(it) }) return text
        val out = StringBuilder(text.length)
        for (c in text) out.append(if (!isControl(c)) c else if (c == '\u007f') '␡' else (0x2400 + c.code).toChar())
        return out.toString()
    }

    private fun isControl(c: Char) = c == '\u007f' || (c < ' ' && c != '\t' && c != '\n' && c != '\r')

    /**
     * A wrapper whose quoting does not balance is kept: the script's end cannot be known. Positional arguments after
     * the script can change it, so such calls are kept too.
     */
    private fun withoutWrapper(command: String): String {
        val trimmed = command.trim()
        if (ShellSplit.hasRest(trimmed)) return trimmed
        val joined = if ("\\\n" in trimmed) joinLines(trimmed) else trimmed
        var tokens = ShellWords.split(joined) ?: return trimmed
        val executable = tokens.firstOrNull()?.let(::baseName)?.lowercase() ?: return trimmed
        val program = executable.removeSuffix(".exe")
        if (program.isEmpty()) return trimmed
        if (joined != trimmed && executable in WINDOWS_SHELLS) {
            tokens = ShellWords.split(trimmed) ?: return trimmed
            if (tokens.firstOrNull()?.let(::baseName)?.lowercase() != executable) return trimmed
        }
        val script = when {
            program in SHELLS -> shellScriptIndex(program, tokens)
            executable in WINDOWS_SHELLS -> windowsScriptIndex(program, tokens)
            else -> null
        }
        if (script == null || script != tokens.size - 1) return trimmed
        return tokens[script].trim().ifEmpty { trimmed }
    }

    private fun baseName(token: String) = token.substringAfterLast('/').substringAfterLast('\\')

    /** `shellCommandArgumentIndex`: where the script of `bash -euo pipefail -c "…"` is; null when it is no `-c` call. */
    private fun shellScriptIndex(shell: String, tokens: List<String>): Int? {
        var commandMode = false
        var index = 1
        while (index < tokens.size) {
            val option = tokens[index]
            if (option == "--" || option == "-") return if (commandMode) index + 1 else null
            if (!(option.startsWith('-') || option.startsWith('+'))) return if (commandMode) index else null
            val attachesName = shell == "zsh" || shell == "ksh"
            val takesValue = if (attachesName) LETTERS.matches(option) && option.indexOf('o') == option.length - 1 else BUNDLE_WITH_VALUE.matches(option)
            val flags = if (attachesName) option.substringBefore('o') else option
            val hasShortCommand = (if (shell == "zsh") ZSH_C else SHORT_C).matches(flags)
            if (shell == "zsh" && ZSH_B.matches(flags)) return if (commandMode || hasShortCommand) index + 1 + (if (takesValue) 1 else 0) else null
            if (hasShortCommand && shell != "fish") {
                index += if (attachesName) (if (takesValue) 1 else 0) else flags.count { it == 'o' || it == 'O' }
                commandMode = true
                index++
                continue
            }
            if (option in OPTIONS_WITH_VALUE || takesValue) {
                index += 2
                continue
            }
            if (option == "--command" || hasShortCommand) return index + if (shell != "fish" && tokens.getOrNull(index + 1) == "--") 2 else 1
            index++
        }
        return if (commandMode) tokens.size else null
    }

    /** `windowsShellScriptIndex`: the word after `/c` of cmd, after `-Command` (or a prefix of it) of PowerShell. */
    private fun windowsScriptIndex(shell: String, tokens: List<String>): Int? {
        var index = 1
        while (index < tokens.size) {
            val option = tokens[index].lowercase()
            if (shell == "cmd") {
                if (option == "/c") return index + 1
                if (!option.startsWith("/")) return null
                index++
                continue
            }
            val parameter = powerShellParameter(option)
            if (parameter == "command") return index + 1
            // pwsh prints its version and exits at -Version; Windows PowerShell reads a version and runs.
            if (parameter == "version" && shell.startsWith("pwsh")) return null
            if (parameter != null && parameter in POWERSHELL_OPTIONS_WITH_VALUE) {
                index += 2
                continue
            }
            if (parameter == null || parameter !in POWERSHELL_FLAGS) return null
            index++
        }
        return null
    }

    /** PowerShell takes any prefix of a parameter at least as long as its shortest form, and a few aliases. */
    internal fun powerShellParameter(token: String): String? {
        if (!token.startsWith("-")) return null
        val key = token.substring(1).lowercase()
        for ((name, shortest, aliases) in POWERSHELL_PARAMETERS) {
            if (key in aliases) return name
            if (key.length >= shortest.length && name.startsWith(key)) return name
        }
        return null
    }

    /** `withoutShellLineContinuations` with `joinCrlf` false: a backslash before a line break joins the lines. */
    private fun joinLines(command: String): String {
        val out = StringBuilder(command.length)
        var quote: String? = null
        var escaping = false
        var index = 0
        while (index < command.length) {
            val c = command[index]
            when {
                escaping -> {
                    out.append(c)
                    escaping = false
                }
                c == '\\' && quote != "'" -> {
                    if (quote != "$'" && command.getOrNull(index + 1) == '\n') {
                        index += 2
                        continue
                    }
                    out.append(c)
                    escaping = true
                }
                quote != null -> {
                    if (c == (if (quote == "$'") '\'' else quote[0])) quote = null
                    out.append(c)
                }
                c == '$' && (command.getOrNull(index + 1) == '$' || command.getOrNull(index + 1) == '\'') -> {
                    if (command[index + 1] == '\'') quote = "$'"
                    out.append(c).append(command[index + 1])
                    index += 2
                    continue
                }
                else -> {
                    if (c == '"' || c == '\'') quote = c.toString()
                    out.append(c)
                }
            }
            index++
        }
        return out.toString()
    }

    private data class Parameter(val name: String, val shortest: String, val aliases: Set<String>)

    private fun p(name: String, shortest: String, vararg aliases: String) = Parameter(name, shortest, aliases.toSet())

    private val SHELLS = setOf("sh", "bash", "zsh", "dash", "ash", "ksh", "fish")
    private val WINDOWS_SHELLS = setOf("cmd", "cmd.exe", "powershell", "powershell.exe", "pwsh", "pwsh.exe")
    private val OPTIONS_WITH_VALUE = setOf("-o", "-O", "--rcfile", "--init-file")

    /** `-euo pipefail` and `+o history`: a short-option bundle ending in o or O takes the next word. */
    private val BUNDLE_WITH_VALUE = Regex("[-+][a-zA-Z]*[oO]")
    private val LETTERS = Regex("[-+][a-zA-Z]+")
    private val ZSH_C = Regex("[-+][a-zA-Z]*c[a-zA-Z]*")
    private val SHORT_C = Regex("-[a-zA-Z]*c[a-zA-Z]*")
    private val ZSH_B = Regex("[-+][a-zA-Z]*b[a-zA-Z]*")
    private val POWERSHELL_PARAMETERS = listOf(
        p("command", "c"), p("configurationname", "config"), p("encodedcommand", "e", "ec"), p("executionpolicy", "ex", "ep"),
        p("file", "f"), p("inputformat", "inp", "if"), p("mta", "mta"), p("nologo", "nol"), p("noninteractive", "noni"),
        p("noprofile", "nop"), p("outputformat", "o", "of"), p("sta", "sta"), p("version", "v"), p("windowstyle", "w"),
        p("workingdirectory", "wo", "wd"),
    )
    private val POWERSHELL_FLAGS = setOf("mta", "nologo", "noninteractive", "noprofile", "sta")
    private val POWERSHELL_OPTIONS_WITH_VALUE = setOf(
        "configurationname", "executionpolicy", "inputformat", "outputformat", "version", "windowstyle", "workingdirectory",
    )
}
