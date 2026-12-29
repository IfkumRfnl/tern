package dev.terncode.diff

import java.io.ByteArrayOutputStream

/**
 * Reads what `git diff --patch --src-prefix=a/ --dst-prefix=b/` writes, as T3's server runs it. The lines of a hunk are counted
 * by its header, so a removed line that reads `-- a/file` is a line and not the head of a file. Text that is none of it is
 * left out; nothing throws, and a patch that stops in the middle gives what is there.
 */
object PatchReader {
    /** T3's own end of a patch that it cut off (`CHECKPOINT_DIFF_TRUNCATED_MARKER`). */
    private const val CUT = "\n\n[truncated]"

    /** [folder] comes before every name: a patch of another repository. */
    fun read(text: String, folder: String = ""): Patch {
        val isCut = text.endsWith(CUT)
        return Patch(Reading(text, if (isCut) text.length - CUT.length else text.length, folder.trimEnd('/')).files(), isCut)
    }
}

private class Reading(private val text: String, private val limit: Int, private val folder: String) {
    private val files = ArrayList<PatchFile>()
    private var at = 0
    private var lineEnd = 0
    private var head: Head? = null

    /** What is known of a file before its first hunk. */
    private inner class Head(val line: String) {
        var old: String? = null
        var new: String? = null
        var change = FileChange.Modified
        var isBinary = false
        var oldMode: String? = null
        var newMode: String? = null

        /** `---` and `+++` were there: they say it best. */
        var isNamed = false
        val lines = PatchLines(text)
        val hunks = ArrayList<Hunk>()
    }

    fun files(): List<PatchFile> {
        while (at < limit) {
            lineEnd = text.indexOf('\n', at).let { if (it < 0 || it > limit) limit else it }
            line()
            if (at <= lineEnd) at = lineEnd + 1
        }
        close()
        return files
    }

    private fun starts(with: String) = text.startsWith(with, at) && at + with.length <= lineEnd

    private fun after(prefix: String): String = text.substring(at + prefix.length, lineEnd).removeSuffix("\r")

    private fun line() {
        if (starts(DIFF)) {
            close()
            head = Head(after(DIFF))
            return
        }
        val h = head ?: return
        when {
            starts("@@ ") -> hunk(h)
            h.hunks.isNotEmpty() -> Unit
            starts("--- ") -> {
                h.old = pathOf(after("--- "), "a/")
                h.isNamed = true
            }
            starts("+++ ") -> h.new = pathOf(after("+++ "), "b/")
            else -> extended(h)
        }
    }

    private fun extended(h: Head) {
        when {
            starts("new file mode ") -> h.change = FileChange.Added
            starts("deleted file mode ") -> h.change = FileChange.Deleted
            starts("old mode ") -> h.oldMode = after("old mode ")
            starts("new mode ") -> h.newMode = after("new mode ")
            starts("rename from ") -> moved(h, FileChange.Renamed, old = after("rename from "))
            starts("rename to ") -> moved(h, FileChange.Renamed, new = after("rename to "))
            starts("copy from ") -> moved(h, FileChange.Copied, old = after("copy from "))
            starts("copy to ") -> moved(h, FileChange.Copied, new = after("copy to "))
            starts("Binary files ") || starts("GIT binary patch") -> h.isBinary = true
        }
    }

    private fun moved(h: Head, change: FileChange, old: String? = null, new: String? = null) {
        h.change = change
        old?.let { h.old = unquoted(it) }
        new?.let { h.new = unquoted(it) }
        h.isNamed = true
    }

    private fun hunk(h: Head) {
        val m = HUNK.find(text.substring(at, lineEnd)) ?: return
        val (oldStart, oldCount, newStart, newCount, section) = m.destructured
        val starts = number(oldStart) to number(newStart)
        val counts = count(oldCount) to count(newCount)
        val first = h.lines.size
        at = lineEnd + 1
        body(h.lines, starts, counts)
        h.hunks += Hunk(first, h.lines.size, starts.first, counts.first, starts.second, counts.second, section.trim())
    }

    private fun number(s: String) = s.toIntOrNull() ?: 0
    private fun count(s: String) = if (s.isEmpty()) 1 else number(s)

    /** Leaves [at] behind the hunk. */
    private fun body(lines: PatchLines, starts: Pair<Int, Int>, counts: Pair<Int, Int>) {
        var old = starts.first
        var new = starts.second
        val oldEnd = old + counts.first
        val newEnd = new + counts.second
        while (at < limit) {
            lineEnd = text.indexOf('\n', at).let { if (it < 0 || it > limit) limit else it }
            val sign = if (at < lineEnd) text[at] else ' '
            if (sign == '\\') {
                lines.endsWithoutBreak()
            } else {
                if (old >= oldEnd && new >= newEnd) break
                when (sign) {
                    '+' -> lines.add(at + 1, lineEnd, LineKind.Added, 0, new++)
                    '-' -> lines.add(at + 1, lineEnd, LineKind.Removed, old++, 0)
                    ' ' -> lines.add(minOf(at + 1, lineEnd), lineEnd, LineKind.Same, old++, new++)
                    // Not a line of a hunk: it is shorter than it says.
                    else -> break
                }
            }
            at = lineEnd + 1
        }
        // The line that was just looked at is the next one to read.
        lineEnd = at - 1
    }

    private fun close() {
        val h = head ?: return
        head = null
        if (!h.isNamed) names(h)
        val old = if (h.change == FileChange.Added) null else h.old ?: h.new
        val new = if (h.change == FileChange.Deleted) null else h.new ?: h.old
        val modes = if (h.oldMode != null && h.newMode != null) PatchFile.Modes(h.oldMode!!, h.newMode!!) else null
        files += PatchFile(old?.let(::placed), new?.let(::placed), h.change, h.isBinary, modes, h.hunks, h.lines)
    }

    private fun placed(path: String) = if (folder.isEmpty()) path else "$folder/$path"

    /** Without `---` and `+++` (an empty file, a mode, a binary) only the first line has the names; both are the same there. */
    private fun names(h: Head) {
        val line = h.line
        if (line.startsWith('"')) {
            val end = quoteEnd(line)
            h.old = unquoted(line.substring(0, end)).removePrefix("a/")
            h.new = unquoted(line.substring(end).trim()).removePrefix("b/")
            return
        }
        if (line.endsWith('"') && " \"" in line) {
            val from = line.indexOf(" \"")
            h.old = line.substring(0, from).removePrefix("a/")
            h.new = unquoted(line.substring(from + 1)).removePrefix("b/")
            return
        }
        // `a/one two b/one two`: the space in the middle parts two equal halves.
        val middle = line.length / 2
        val isPair = line.length % 2 == 1 && line[middle] == ' '
        h.old = (if (isPair) line.substring(0, middle) else line.substringBefore(" b/")).removePrefix("a/")
        h.new = (if (isPair) line.substring(middle + 1) else line.substringAfter(" b/", line)).removePrefix("b/")
    }

    /** Git ends a name with a space in it by a tab. Null for `/dev/null`. */
    private fun pathOf(field: String, prefix: String): String? {
        val name = unquoted(field.removeSuffix("\t"))
        return if (name == "/dev/null") null else name.removePrefix(prefix)
    }

    private fun quoteEnd(s: String): Int {
        var i = 1
        while (i < s.length && s[i] != '"') i += if (s[i] == '\\') 2 else 1
        return minOf(i + 1, s.length)
    }

    /** `"caf\303\251"`: git writes bytes that are not plain as C does. */
    private fun unquoted(s: String): String {
        if (s.length < 2 || !s.startsWith('"') || !s.endsWith('"')) return s
        val out = ByteArrayOutputStream(s.length)
        var i = 1
        while (i < s.length - 1) {
            if (s[i] != '\\') {
                val c = s.codePointAt(i)
                out.writeBytes(String(Character.toChars(c)).toByteArray())
                i += Character.charCount(c)
                continue
            }
            val octal = s.substring(i + 1, minOf(i + 4, s.length - 1))
            if (octal.length == 3 && octal.all { it in '0'..'7' }) {
                out.write(octal.toInt(8))
                i += 4
            } else {
                out.write(ESCAPES[s[i + 1]] ?: s[i + 1].code)
                i += 2
            }
        }
        return out.toString(Charsets.UTF_8)
    }

    private companion object {
        const val DIFF = "diff --git "
        val HUNK = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(.*)""", RegexOption.DOT_MATCHES_ALL)
        val ESCAPES = mapOf('n' to 10, 't' to 9, 'r' to 13, 'a' to 7, 'b' to 8, 'f' to 12, 'v' to 11)
    }
}
