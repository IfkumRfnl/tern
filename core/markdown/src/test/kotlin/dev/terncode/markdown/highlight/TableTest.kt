package dev.terncode.markdown.highlight

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

@Timeout(120)
class TableTest {
    private val names = listOf("", "key", "str", "num", "const", "com", "fn", "type", "prop", "tag", "attr", "add", "del", "hunk", "var", "punct", "op", "sp", "esc", "re", "bool", "param")

    private fun show(language: Language, text: String): String {
        val result = Highlighter().highlight(language, text)
        return (0 until result.lineCount).joinToString("\n") { line ->
            (result.firstRun(line) until result.firstRun(line + 1)).joinToString("") { run ->
                val piece = text.substring(result.start(line, run), result.end(run))
                if (result.kind(run) == Token.PLAIN || result.kind(run) == Token.PUNCTUATION || piece.isBlank()) piece else piece.takeWhile { it == ' ' } + "${names[result.kind(run)]}[${piece.trim()}]" + piece.takeLastWhile { it == ' ' }
            }
        }
    }

    private fun check(name: String, text: String, expected: String) = assertEquals(expected, show(assertNotNull(Language.of(name)).let { Language.of(name)!! }, text))

    @Test
    fun `a few of them`() {
        check("swift", "let x = \"a\" // n\n/* a /* b */\n*/ func", "key[let] var[x] op[=] str[\"a\"] com[// n]\ncom[/* a /* b */]\ncom[*/] key[func]")
        check("lua", "local s = [[a\nb]] -- c\n--[[ d\n]] nil", "key[local] var[s] op[=] str[[[a]\nstr[b]]] com[-- c]\ncom[--[[ d]\ncom[]]] const[nil]")
        check("ruby", "def ok?\n  @name = 'x' # y", "key[def] var[ok?]\n  prop[@name] op[=] str['x'] com[# y]")
        check("php", "\$a = new Foo(1);", "prop[\$a] op[=] key[new] fn[Foo](num[1]);")
        check("csharp", "var s = @\"a\nb\"; Console.Write(x);", "key[var] var[s] op[=] str[@\"a]\nstr[b\"]; type[Console].fn[Write](var[x]);")
        check("ini", "[core]\nname = true ; c", "tag[[core]]\nprop[name] = const[true] com[; c]")
        check("powershell", "Get-Item \$env:X <# a\nb #> IF", "type[Get-Item] prop[\$env]:type[X] com[<# a]\ncom[b #>] key[IF]")
        check("dockerfile", "FROM a AS b\nRUN x \$Y", "key[FROM] a key[AS] b\nkey[RUN] x prop[\$Y]")
        check("haskell", "f x = x -- c\n{- a {- b -} -} where", "var[f x] op[=] var[x] com[-- c]\ncom[{- a {- b -} -}] key[where]")
        check("terraform", "resource \"a\" \"b\" {\n  name = \"c\"\n}", "key[resource] str[\"a\" \"b\"] {\n  prop[name] = str[\"c\"]\n}")
        check("clojure", "(defn f [x] nil) ; c", "(key[defn] f [x] const[nil]) com[; c]")
    }

    /** The runs of every line cover it, whatever the text; a line takes as long as it is. */
    @Test
    fun `anything goes`() {
        val random = Random(7)
        val parts = listOf("\"", "'", "`", "/*", "*/", "//", "#", "--", "[[", "]]", "{-", "-}", "\\", "$", "@", "a", "Foo(", "12.5e3", " ", "\n", "{", "}", "<", ">", "=", ":", "é", "\uD83D\uDE00", "%", "!", "''", "\"\"\"")
        for (language in Language.entries) repeat(20) {
            val text = (0 until 120).joinToString("") { parts[random.nextInt(parts.size)] }
            val result = Highlighter().highlight(language, text)
            val lines = text.split('\n')
            assertEquals(lines.size, result.lineCount, language.name)
            var from = 0
            for ((i, line) in lines.withIndex()) {
                var at = from
                for (run in result.firstRun(i) until result.firstRun(i + 1)) {
                    assertEquals(at, result.start(i, run), "${language.name} $text")
                    at = result.end(run)
                }
                if (line.isNotEmpty()) assertEquals(from + line.length, at, "${language.name} line $i of $text")
                from += line.length + 1
            }
        }
    }

    @Test
    fun `every name of the official client has colours, but those that have none`() {
        val none = setOf("plain", "plaintext", "text", "txt", "csv", "tsv")
        val file = java.io.File(generateSequence(java.io.File("").absoluteFile) { it.parentFile }.first { java.io.File(it, "settings.gradle.kts").exists() }, ".t3ref/apps/mobile/src/lib/highlights.generated.ts")
        if (!file.exists()) return
        val all = Regex("^  \"?([^\"\\s:]+)\"?: \\d+,").let { r -> file.readLines().takeWhile { "THEME_STYLES" !in it }.mapNotNull { r.find(it)?.groupValues?.get(1) } }
        assertEquals(emptyList<String>(), all.filter { it !in none && Language.of(it) == null })
    }
}
