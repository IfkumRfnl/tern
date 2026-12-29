// Ported from T3 Code packages/shared/src/fileLinks.ts (`expandHomePath`, `resolveMarkdownLinkPath`),
// apps/mobile/src/features/files/filePath.ts (`resolveFileLinkPath`), packages/client-runtime/src/workspaceBasenameLookup.ts
// (`cdOperands`, `agentWorkingDirectories`) and state/threadCheckpoints.ts (`findLatestTurnChangingFile`) at bd8b92385,
// MIT, see NOTICE.
package dev.terncode.live

/** Where the path of a link leads, and where an agent worked. No Android. */
internal object LinkPaths {
    /** The folders asked for one file at most, as the machine takes them. */
    private const val MOST = 64

    /** `~/x` under the home of the machine, `../x` beside [cwd]; any other path as it is. Null: it leads nowhere. */
    fun resolve(path: String, cwd: String, home: String?): String? {
        val windows = isWindows(cwd)
        if (path.startsWith("~/") || (windows && path.startsWith("~\\"))) return underHome(path, cwd, home)
        if (isAbsolute(path) || path.split('/', '\\').none { it == ".." }) return path
        val inside = collapse(emptyList(), path)
        if (inside != null) return inside.joinToString("/")
        if (cwd.startsWith("\\\\")) return null
        val root = if (windows) cwd.take(2) + "\\" else "/"
        val from = cwd.drop(if (windows) 2 else 0).split('/', '\\').filter { it.isNotEmpty() }
        return collapse(from, path)?.let { root + it.joinToString(if (windows) "\\" else "/") }
    }

    /** Null above the first folder. */
    private fun collapse(from: List<String>, path: String): List<String>? {
        val out = ArrayList(from)
        for (s in path.split('/', '\\')) when (s) {
            "", "." -> Unit
            ".." -> if (out.isEmpty()) return null else out.removeAt(out.lastIndex)
            else -> out += s
        }
        return out
    }

    private fun underHome(path: String, cwd: String, home: String?): String? {
        val base = home?.ifEmpty { null } ?: HOME.find(cwd)?.value ?: return null
        val rest = path.drop(2)
        return if (isWindows(base)) base.trimEnd('/', '\\') + "\\" + rest.replace('/', '\\') else base.trimEnd('/') + "/" + rest.trimStart('/')
    }

    /** The folders that [commands] (the oldest first) went into, the latest first: a reply names paths from where the agent worked. */
    fun folders(commands: List<String>, cwd: String, home: String?): List<String> {
        val out = LinkedHashSet<String>()
        for (command in commands.asReversed()) {
            if ("cd" !in command) continue
            for (operand in operands(command).asReversed()) literal(operand, cwd, home)?.let { out += it }
            if (out.size >= MOST) break
        }
        out -= cwd
        return out.take(MOST)
    }

    /** What the `cd` commands of a script go to, also inside `sh -c "…"`. */
    fun operands(script: String): List<String> {
        val out = ArrayList<String>()
        val words = ArrayList<String>()
        var isOpen = false
        fun end() {
            val name = words.firstOrNull().orEmpty()
            val rest = words.drop(1)
            if (name == "cd") {
                var i = rest.indexOfFirst { !OPTION.matches(it) }.let { if (it < 0) rest.size else it }
                if (rest.getOrNull(i) == "--") i++
                val to = rest.getOrNull(i) ?: "~"
                if (to != "-") out += to
            } else if (SHELL.containsMatchIn(name)) {
                val flag = rest.takeWhile { it != "--" }.indexOfFirst { SCRIPT.matches(it) }
                val inner = if (flag < 0) null else rest.getOrNull(if (rest.getOrNull(flag + 1) == "--") flag + 2 else flag + 1)
                if (inner != null && inner.length > 1 && inner[0] in "\"'" && inner.last() == inner[0]) out += operands(inner.substring(1, inner.length - 1))
            }
            words.clear()
            isOpen = false
        }
        for (m in TOKEN.findAll(script)) {
            val t = m.value
            // What follows is data, and where it ends is the shell's to say.
            if (t[0] !in "\"'#" && HERE.containsMatchIn(t)) break
            when {
                t[0] in ";&|()\n" -> end()
                t[0] == ' ' || t[0] == '\t' || (!isOpen && t[0] == '#') -> isOpen = false
                isOpen -> words[words.lastIndex] += t
                else -> {
                    words += t
                    isOpen = true
                }
            }
        }
        end()
        return out
    }

    /** Null for what only the shell can read, and for a folder of another machine. */
    private fun literal(operand: String, cwd: String, home: String?): String? {
        val path = when {
            operand[0] == '"' || operand[0] == '\'' -> operand.drop(1).dropLast(1)
            operand == "~" -> underHome("~/", cwd, home)?.trimEnd('/', '\\')
            operand.startsWith("~/") || (isWindows(cwd) && operand.startsWith("~\\")) -> underHome(operand, cwd, home)
            else -> operand
        } ?: return null
        if (!isAbsolute(path) || path.startsWith("\\\\") || path.startsWith("//") || path.any { it in "$`*?[]{}\"'" }) return null
        return if ('\\' in path && !isWindows(path)) null else path
    }

    /** What one turn changed: its number, its files, and whether these are only the first of them. */
    class Turn(val number: Int, val files: List<String>, val isCut: Boolean, val count: Int = files.size)

    /**
     * The latest turn that changed the file a link names, with its path there. A bare name counts when one changed file
     * alone has it. Never an older turn past one that leaves it open.
     */
    fun changedIn(turns: List<Turn>, link: String): Pair<Turn, String>? {
        val path = link.replace('\\', '/').replace(Regex("^(?:\\./)+"), "")
        for (turn in turns.sortedByDescending { it.number }) {
            val found = if (path in turn.files) listOf(path) else if ('/' in path) emptyList() else turn.files.filter { it.endsWith("/$path") }.distinct()
            if (found.size == 1 && (found[0] == path || !turn.isCut)) return turn to found[0]
            if (found.isNotEmpty() || turn.isCut) return null
        }
        return null
    }

    fun isWindows(path: String) = WINDOWS.containsMatchIn(path) || path.startsWith("\\\\")

    fun isAbsolute(path: String) = path.startsWith('/') || isWindows(path)

    /** [path] in [folder], with that machine's slashes. */
    fun join(folder: String, path: String): String =
        if (isWindows(folder)) folder.trimEnd('/', '\\') + "\\" + path.replace('/', '\\') else folder.trimEnd('/') + "/" + path.trimStart('/')

    private val WINDOWS = Regex("^[A-Za-z]:[\\\\/]")
    private val HOME = Regex("^(?:/Users/[^/]+|/home/[^/]+|/root(?=/|$)|[A-Za-z]:[\\\\/][Uu]sers[\\\\/][^\\\\/]+)")
    private val TOKEN = Regex("(?<![^\\s;&|()])#[^\\n]*|\"[^\"]*\"|'[^']*'|[;&|()\\n]|[ \\t]+|[^\\s;&|()\"']+")
    private val OPTION = Regex("-[LPe@]+")
    private val SHELL = Regex("(?:^|/)(?:ba|z|da|k|mk|a)?sh$")
    private val SCRIPT = Regex("-[a-np-zA-NP-Z]*c[a-np-zA-NP-Z]*")
    private val HERE = Regex("(?<!<)<<(?!<)")
}
