package dev.terncode.feature.thread.text

import java.net.URLDecoder

/**
 * Which links and code in a sentence name a file, and what their chip says: T3's `parseMarkdownFileLink`,
 * `ENRICHED_INLINE_FILE_LINK_REGEX` and `fileLinkLabel` (packages/shared/src/{markdownLinks,fileLinks}.ts,
 * apps/mobile/src/lib/enrichedLinkPresentation.ts), with bare dotfiles as at bd8b92385.
 */
internal object FileRefs {
    class Ref(val path: String, val line: Int = 0, val column: Int = 0, val endLine: Int = 0) {
        /** `patches/`: a link may name a folder by its slash at the end. */
        val folder: Boolean get() = path.endsWith('/') || path.endsWith('\\')

        /** "Words.kt · L12", "Words.kt · L12–20", "Words.kt · L12:C3". */
        val label: String
            get() {
                val name = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifEmpty { path }
                if (line <= 0) return name
                val at = "L$line" + when {
                    endLine > 0 -> "–$endLine"
                    column > 0 -> ":C$column"
                    else -> ""
                }
                return "$name · $at"
            }
    }

    /** A link's destination as a file, or null for a web address and the rest. */
    fun ofHref(raw: String): Ref? {
        val href = raw.trim().removeSurrounding("<", ">")
        if (href.isEmpty() || href.startsWith("#") || href.startsWith("//")) return null
        val sandbox = href.startsWith("sandbox:/", ignoreCase = true)
        val fileUrl = href.startsWith("file:", ignoreCase = true)
        val rest = when {
            sandbox -> href.substring("sandbox:".length)
            fileUrl -> href.substring("file:".length).let { if (it.startsWith("//")) it.substring(2).let { r -> if (r.startsWith("/")) r else "/" + r.substringAfter('/', "") } else it }
            else -> href
        }
        val hashAt = rest.indexOf('#')
        val beforeHash = if (hashAt >= 0) rest.substring(0, hashAt) else rest
        val hash = if (hashAt >= 0) decode(rest.substring(hashAt)) else ""
        val queryAt = beforeHash.indexOf('?')
        val path = stripDrive(decode((if (queryAt >= 0) beforeHash.substring(0, queryAt) else beforeHash).trim()))
        if (path.isEmpty() || hasScheme(path)) return null
        val ref = split(path, hash)
        if (ELIDED.containsMatchIn(ref.path)) return null
        if (sandbox || fileUrl || looksLikeFile(ref.path, path)) return ref
        if (path.startsWith("/") || path.startsWith("\\") || isWindowsAbsolute(path) || !path.contains('\\')) return null
        val forward = split(path.replace('\\', '/'), hash)
        return forward.takeIf { !ELIDED.containsMatchIn(it.path) && looksLikeFile(it.path, path.replace('\\', '/')) }
    }

    /** Code in a sentence that is a path: `src/a.kt`, `a.kt:12`, `./run.sh`; not `Build.ps1` alone. */
    fun ofCode(code: String): Ref? {
        val text = code.trim()
        if (text.isEmpty() || !INLINE.matches(text)) return null
        return ofHref(text)
    }

    private fun split(path: String, hash: String): Ref {
        val suffix = SUFFIX.find(path)
        val m = suffix ?: HASH.matchEntire(hash) ?: return Ref(path)
        val line = m.groupValues[1].toIntOrNull() ?: 0
        val column = m.groupValues[2].toIntOrNull() ?: 0
        val end = m.groupValues[3].toIntOrNull() ?: 0
        return Ref(
            path = if (suffix != null) path.substring(0, suffix.range.first) else path,
            line = line.coerceAtLeast(0),
            column = if (line > 0) column else 0,
            endLine = if (line > 0 && end > line) end else 0,
        )
    }

    private fun looksLikeFile(path: String, authored: String): Boolean = when {
        isWindowsAbsolute(path) || RELATIVE_PREFIX.containsMatchIn(path) -> true
        path.startsWith("/") -> ROOTS.any { authored.startsWith(it) } || POSITION.containsMatchIn(authored) ||
            authored.substringAfterLast('/').let { it in NO_EXTENSION || EXTENSION.containsMatchIn(it.trimEnd()) || DOTFILE_ONLY.matches(it) }
        path in NO_EXTENSION || DOTFILE_ONLY.matches(path) -> true
        else -> RELATIVE_PATH.matches(authored) || RELATIVE_NAME.matches(path)
    }

    private fun hasScheme(path: String): Boolean {
        if (isWindowsAbsolute(path)) return false
        val m = SCHEME.matchEntire(path) ?: return false
        val rest = m.groupValues[2]
        return rest.startsWith("//") || !POSITION_ONLY.matches(rest)
    }

    private fun isWindowsAbsolute(path: String) = WINDOWS_ABSOLUTE.containsMatchIn(path) || path.startsWith("\\\\")

    private fun stripDrive(path: String) = if (SLASHED_DRIVE.containsMatchIn(path)) path.substring(1) else path

    private fun decode(s: String): String = if ('%' !in s) s else runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private val NO_EXTENSION = setOf(
        "Makefile", "makefile", "GNUmakefile", "Dockerfile", "Containerfile", "Justfile", "justfile", "Rakefile", "Gemfile",
        "Procfile", "Brewfile", "Caddyfile", "Vagrantfile", "Jenkinsfile", "Podfile", "Fastfile", "BUILD", "WORKSPACE", "LICENSE",
        "LICENCE", "COPYING", "NOTICE", "AUTHORS", "CONTRIBUTORS", "CHANGELOG", "README", "CODEOWNERS",
    )
    private val ROOTS = listOf(
        "Users", "home", "tmp", "var", "etc", "opt", "mnt", "Volumes", "private", "root", "usr", "bin", "sbin", "lib", "lib64", "srv",
        "dev", "proc", "sys", "run", "boot", "media", "workspace", "workspaces",
    ).map { "/$it/" }

    /** `.gitignore`: no name before its only dot. */
    private const val DOTFILE = "\\.[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}_-]*"
    private val DOTFILE_ONLY = Regex("^$DOTFILE$")

    private const val NAME = "[\\p{L}\\p{M}\\p{N}._$+@()\\[\\]-]"
    private const val NAME_NO_AT = "[\\p{L}\\p{M}\\p{N}._$+()\\[\\]-]"
    private const val AT = "(?::\\d+(?::\\d+|-\\d+)?|#[Ll]\\d+(?:[Cc]\\d+|-[Ll]?\\d+)?)"
    private val NO_EXTENSION_ALT = NO_EXTENSION.joinToString("|") { Regex.escape(it) }

    private val INLINE = Regex(
        "^(?!\\S*://)(?:(?:\\.{1,2}[\\\\/]|~[\\\\/]|/(?:${ROOTS.joinToString("|") { it.trim('/') }})/|[A-Za-z]:[\\\\/])[^\\s`]+" +
            "|(?:$NAME+[\\\\/])+(?:$NAME+\\.[A-Za-z0-9_-]+|$DOTFILE|$NO_EXTENSION_ALT)$AT?" +
            "|(?:$NAME_NO_AT+\\.[A-Za-z0-9_-]+|$DOTFILE|$NO_EXTENSION_ALT)$AT)$",
    )
    private val RELATIVE_PATH = Regex(
        "^(?:$NAME+(?: +$NAME+)*/)+(?:$NAME+(?: +$NAME+)*(?::\\d+(?::\\d+|-\\d+)?)?)?$",
    )
    private val RELATIVE_NAME = Regex("^$NAME_NO_AT+(?: +$NAME_NO_AT+)*\\.[\\p{L}\\p{M}\\p{N}_-]+(?::\\d+(?::\\d+|-\\d+)?)?$")
    private val RELATIVE_PREFIX = Regex("^(~/|\\.{1,2}/)")
    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):(.*)$", RegexOption.DOT_MATCHES_ALL)
    private val POSITION = Regex(":\\d+(?::\\d+|-\\d+)?$")
    private val POSITION_ONLY = Regex("^\\d+(?::\\d+|-\\d+)?$")
    private val SUFFIX = Regex(":(\\d+)(?::(\\d+)|-(\\d+))?$")
    private val HASH = Regex("^#L(\\d+)(?:C(\\d+)|-L?(\\d+))?$", RegexOption.IGNORE_CASE)
    private val ELIDED = Regex("(?:^|[\\\\/])(?:\\.{3,}|…)(?:[\\\\/]|$)")
    private val EXTENSION = Regex("\\.[A-Za-z0-9_-]+$")
    private val WINDOWS_ABSOLUTE = Regex("^[A-Za-z]:[\\\\/]")
    private val SLASHED_DRIVE = Regex("^/[A-Za-z]:[\\\\/]")
}
