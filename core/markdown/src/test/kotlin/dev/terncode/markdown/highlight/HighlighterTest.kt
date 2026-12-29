package dev.terncode.markdown.highlight

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** Small cases from the languages' own descriptions, then what must hold for any text. */
@Timeout(120)
class HighlighterTest {
    private val names = listOf("", "key", "str", "num", "const", "com", "fn", "type", "prop", "tag", "attr", "add", "del", "hunk", "var", "punct", "op", "sp", "esc", "re", "bool", "param")

    /** Lines with the runs that have a colour as `kind[text]`. Punctuation is shown bare, as it is only dimmed. */
    private fun show(language: Language, text: String): String {
        val result = Highlighter().highlight(language, text)
        return (0 until result.lineCount).joinToString("\n") { line ->
            (result.firstRun(line) until result.firstRun(line + 1)).joinToString("") { run ->
                val piece = text.substring(result.start(line, run), result.end(run))
                val kind = result.kind(run)
                if (kind == Token.PLAIN || kind == Token.PUNCTUATION || piece.isBlank()) piece
                else piece.takeWhile { it == ' ' } + "${names[kind]}[${piece.trim()}]" + piece.takeLastWhile { it == ' ' }
            }
        }
    }

    private fun check(language: Language, text: String, expected: String) = assertEquals(expected, show(language, text))

    /** The groups of the official client (@pierre/highlights 0.5.0, the same lines through its codeToTokens). */
    @Test
    fun `groups as in the official client`() {
        check(
            Language.C,
            "std::string input = scn.next();\nauto values = parse<int>(input, 42);\nthis->a = nullptr;",
            "sp[std]::type[string] var[input] op[=] var[scn].fn[next]();\ntype[auto] var[values] op[=] var[parse]op[<]type[int]op[>](var[input], num[42]);\nsp[this]op[->]prop[a] op[=] const[nullptr];",
        )
        check(
            Language.SCRIPT,
            "this.items.push({ ok: true }); let s = \"a\\nb\";",
            "sp[this].prop[items].fn[push]({ var[ok]: bool[true] }); key[let] var[s] op[=] str[\"a]esc[\\n]str[b\"];",
        )
        check(
            Language.KOTLIN,
            "val a = this.x ?: null; if (b is C && t == true) items.map { it.uppercase() }",
            "key[val] var[a] op[=] sp[this].prop[x] op[?]: const[null]; key[if] (var[b] op[is] type[C] op[&&] var[t] op[==] bool[true]) var[items].fn[map] { var[it].fn[uppercase]() }",
        )
        check(
            Language.JAVA,
            "Object o = new ArrayList<>(); boolean b = o instanceof String && this.x == null;",
            "type[Object] var[o] op[= new] type[ArrayList]op[<>](); type[boolean] var[b] op[=] var[o] op[instanceof] type[String] op[&&] sp[this].prop[x] op[==] const[null];",
        )
        check(Language.PYTHON, "if a and not b: self.z = len(xs) or True", "key[if] var[a] op[and not] var[b]: sp[self].prop[z] op[=] fn[len](var[xs]) op[or] bool[True]")
        check(
            Language.RUST,
            "use std::collections::HashMap; let m = HashMap::new(); x as u8; self.v",
            "key[use] sp[std]::sp[collections]::type[HashMap]; key[let] var[m] op[=] type[HashMap]::fn[new](); var[x] op[as] type[u8]; sp[self].prop[v]",
        )
        check(Language.GO, "x := fmt.Sprintf(\"%d\", n); return nil, true", "var[x] :op[=] var[fmt].fn[Sprintf](str[\"%d\"], var[n]); key[return] const[nil], bool[true]")
        check(Language.JSON, "{\"v\": null, \"k\": \"x\"}", "{prop[\"v\"]: const[null], prop[\"k\"]: str[\"x\"]}")
        check(
            Language.SHELL,
            "echo 'hi' | grep -v x > /dev/null; for f in *.txt; do cat \"\$f\"; done 2>&1",
            "fn[echo] str['hi'] op[|] fn[grep] var[-v x] op[>] var[/dev/null]op[;] key[for] var[f] key[in] *var[.txt]op[;] key[do] fn[cat] str[\"]var[\$f]str[\"]op[;] key[done] num[2]op[>&]num[1]",
        )
        check(Language.DIFF, "diff --git a b\n--- a/x\n+++ b/x\n@@ -1 +1 @@\n-a\n+b\n c", "fn[diff] param[--git] a b\nkey[---] del[a/x]\nkey[+++] add[b/x]\nhunk[@@ -1 +1 @@]\nkey[-]del[a]\nkey[+]add[b]\n c")
        // Names are variables in code, not in prose or settings.
        check(Language.SWIFT, "let x = foo.bar(1) + y", "key[let] var[x] op[=] var[foo].fn[bar](num[1]) op[+] var[y]")
        check(Language.LOG, "ERROR something failed: id=3", "key[ERROR] something failed: id=num[3]")
    }

    @Test
    fun `every group has its colour in both themes`() {
        for (dark in listOf(true, false)) {
            assertEquals(0, Inks.of(Token.PLAIN, dark))
            for (kind in 1 until Token.COUNT) assertTrue(Inks.of(kind, dark) ushr 24 == 0xff, "$kind")
        }
        assertEquals(0xffff678d.toInt(), Inks.of(Token.KEYWORD, true))
        assertEquals(0xff636363.toInt(), Inks.of(Token.PUNCTUATION, false))
    }

    @Test
    fun kotlin() {
        check(Language.KOTLIN, "val x: Int = f(1_000L) // n", "key[val] var[x]: type[Int] op[=] fn[f](num[1_000L]) com[// n]")
        check(Language.KOTLIN, "/* a /* b */ c\nd */ in", "com[/* a /* b */ c]\ncom[d */] op[in]")
        check(Language.KOTLIN, "\"a \$b \${c + \"d\"} e\"", "str[\"a] var[\$b] key[\${]var[c] op[+] str[\"d\"]key[}] str[e\"]")
        check(Language.KOTLIN, "\"\"\"x\ny \${1} \\\n\"\"\".z()", "str[\"\"\"x]\nstr[y] key[\${]num[1]key[}] str[\\]\nstr[\"\"\"].fn[z]()")
        check(Language.KOTLIN, "'\\'' + `is ok`", "str[']esc[\\']str['] op[+] `is ok`")
        check(Language.KOTLIN, "@Test fun `x`() = MAX", "attr[@Test] key[fun] `x`() op[=] const[MAX]")
        check(Language.KOTLIN, "\"open\nval", "str[\"open]\nkey[val]")
    }

    @Test
    fun script() {
        check(Language.SCRIPT, "const a = `x \${b ? `y \${c}` : {d: 1}} z`;", "key[const] var[a] op[=] str[`x] key[\${]var[b] op[?] str[`y] key[\${]var[c]key[}]str[`] : {var[d]: num[1]}key[}] str[z`];")
        check(Language.SCRIPT, "`a\n\${\nif\n}b`", "str[`a]\nkey[\${]\nkey[if]\nkey[}]str[b`]")
        check(Language.SCRIPT, "x = /[/\"]+/g; y = a / b / c", "var[x] op[=] re[/[/\"]+/g]; var[y] op[=] var[a] op[/] var[b] op[/] var[c]")
        check(Language.SCRIPT, "return <Foo.Bar id=\"1\">{x}</Foo.Bar>", "key[return] tag[<Foo.Bar] attr[id]op[=]str[\"1\"]op[>]{var[x]}tag[</Foo.Bar]op[>]")
        check(Language.SCRIPT, "f<T>(a < b)", "var[f]op[<]type[T]op[>](var[a] op[<] var[b])")
        check(Language.SCRIPT, "null === undefined /* c", "const[null] op[===] const[undefined] com[/* c]")
    }

    @Test
    fun others() {
        check(Language.JSON, "{\"a\": [1, -2.5e+3, true, \"b\\\"\"]} // c", "{prop[\"a\"]: [num[1], num[-2.5e+3], bool[true], str[\"b\\\"\"]]} com[// c]")
        check(Language.PYTHON, "@app.get\ndef f(self): return f'{x}' # n", "attr[@app.get]\nkey[def] fn[f](sp[self]): key[return] str[f'{x}'] com[# n]")
        check(Language.PYTHON, "x = '''a\n'b''' + r\"\\\"\"", "var[x] op[=] str['''a]\nstr['b'''] op[+] str[r\"\\\"\"]")
        check(Language.PYTHON, "'a\nb = None", "str['a]\nvar[b] op[=] const[None]")
        check(Language.RUST, "let s = r#\"a\"b\"#; let c: &'a str = 'x'; #[test]", "key[let] var[s] op[=] str[r#\"a\"b\"#]; key[let] var[c]: op[&]sp['a] type[str] op[=] str['x']; attr[#[test]]")
        check(Language.RUST, "println!(\"a\nb\"); /* /* */\n*/ fn", "fn[println]op[!](str[\"a]\nstr[b\"]); com[/* /* */]\ncom[*/] key[fn]")
        check(Language.GO, "func f() string { return `a\nb` }", "key[func] fn[f]() type[string] { key[return] str[`a]\nstr[b`] }")
        check(Language.C, "#include <a.h> // x\nauto s = R\"x(a)\" \n)x\"; 1'000", "key[#include] str[<a.h>] com[// x]\ntype[auto] var[s] op[=] str[R\"x(a)\"] \nstr[)x\"]; num[1'000]")
        check(Language.JAVA, "@Override String s = \"\"\"\n a \"b\" \"\"\";", "attr[@Override] type[String] var[s] op[=] str[\"\"\"]\n str[a \"b\" \"\"\"];")
        check(Language.SQL, "select 'it''s', \"c\" from t -- x\nWHERE f(1) = \$a\$ ' \$b\$ \n \$a\$", "key[select] str['it''s'], prop[\"c\"] key[from] t com[-- x]\nkey[WHERE] fn[f](num[1]) = str[\$a\$ ' \$b\$] \n str[\$a\$]")
    }

    @Test
    fun shell() {
        check(Language.SHELL, "if [ \"\$A\" = 'b c' ]; then # n", "key[if] [ str[\"]var[\$A]str[\"] op[=] str['b c'] ]op[;] key[then] com[# n]")
        check(Language.SHELL, "cat <<-'EOF' | x\n\$a if\n\tEOF\nfi", "fn[cat] key[<<-'EOF'] op[|] fn[x]\nstr[\$a if]\nkey[EOF]\nkey[fi]")
        check(Language.SHELL, "A=\${B:-c} echo a#b", "var[A]op[=]var[\${B:-c}] fn[echo] var[a#b]")
        check(Language.SHELL, "\"a\nb\" done", "str[\"a]\nstr[b\"] key[done]")
    }

    @Test
    fun data() {
        check(Language.YAML, "a: 1 # c\n- b: \"x\n  y\"\nc: |\n  d: e\n\n  f\ng: true", "prop[a]: num[1] com[# c]\nkey[-] prop[b]: str[\"x]\n  str[y\"]\nprop[c]: key[|]\n  str[d: e]\n\n  str[f]\nprop[g]: bool[true]")
        check(Language.YAML, "x: a:b *r !t &u", "prop[x]: a:b const[*r] type[!t] const[&u]")
        check(Language.TOML, "[a.b]\nk = \"\"\"x\n\"\"\" # c\nd = 2024-01-02T03:04:05", "type[[a.b]]\nprop[k] = str[\"\"\"x]\nstr[\"\"\"] com[# c]\nprop[d] = num[2024-01-02T03:04:05]")
        check(Language.HTML, "<!-- a\n--><p class=\"x\n y\">&amp; t</p>", "com[<!-- a]\ncom[-->]tag[<p] attr[class]=str[\"x]\n str[y\"]tag[>]const[&amp;] ttag[</p>]")
        check(Language.HTML, "<script>\nif (a) `\n</script><style>a{b:1px}</style>", "tag[<script>]\nkey[if] (var[a]) str[`]\ntag[</script><style>a]{prop[b]:num[1px]}tag[</style>]")
        check(Language.HTML, "<script>\n/* a\n\nb */ if\n</script>", "tag[<script>]\ncom[/* a]\n\ncom[b */] key[if]\ntag[</script>]")
        check(Language.CSS, ".a > #b:hover { color: #fff; w: calc(1% + 2px) } /* x\n*/ @media", "attr[.a] > const[#b]:tag[hover] { prop[color]: num[#fff]; prop[w]: fn[calc](num[1%] + num[2px]) } com[/* x]\ncom[*/] key[@media]")
    }

    @Test
    fun `names of languages`() {
        for (name in "kotlin ts tsx js json py sh rs go c cpp java yaml toml html css sql diff".split(' ')) assertNotNull(Language.of(name), name)
        assertNull(Language.of("brainfuck"))
        assertNull(Language.of(""))
    }

    @Test
    fun `any text, cut at any line, gives the runs of the whole`() {
        for (language in Language.entries) for (case in 0 until 400) {
            val random = Random(case)
            val text = garbage(random, 400)
            val whole = Highlighter().highlight(language, text)
            covers(text, whole)
            val lines = text.split('\n')
            val cut = random.nextInt(lines.size)
            if (cut == 0) continue
            val highlighter = Highlighter()
            val first = highlighter.highlight(language, lines.take(cut).joinToString("\n"))
            val second = highlighter.highlight(language, lines.drop(cut).joinToString("\n"), first.state)
            assertEquals(whole.state, second.state, "$language case $case")
            assertEquals(runs(whole, 0, 0) , runs(first, 0, 0) + runs(second, cut, whole.lineStart(cut)), "$language case $case: $text")
        }
    }

    @Test
    fun `any state is accepted`() {
        for (language in Language.entries) for (case in 0 until 2000) {
            val random = Random(case)
            val text = garbage(random, 60)
            covers(text, Highlighter().highlight(language, text, random.nextInt()))
        }
    }

    @Test
    fun `time is linear in the line`() {
        val nasty = listOf(
            "x", "\"", "'", "`", "/*", "*/", "\${", "{", "}", "/", "/[", "<", "</", "<a", "<!--", "&", "&a", "#", "#[", "r#", "r#\"", "R\"(", ")x", "R\"abc(", "\\", "\"\\",
            "$", "\$a\$", "\$a", "$$", "<<", "<<A", "(", "a(", "@", "a.", "1e", "1.", "-", "--", "0x", ":", "a:", "- ", ": ", "\"a\" :", "[", "]", "=", "|", "!", "'a", "é", "\uD83D", "é ", "</script", "</scrip", " ", "\t", "a ", "\"\"\"", "'''", "$(",
        )
        var worst = 0.0
        var worstCase = ""
        for (language in Language.entries) {
            val lexer = language.create()
            for (piece in nasty) for (state in if (lexer is Table) listOf(0, 1) else listOf(0, 1, 2, 3, 5, 6, 11)) {
                val line = piece.repeat(SHORT / piece.length)
                val before = System.nanoTime()
                lexer.line(line, 0, line.length, state, Runs().also { it.line(0) })
                val ms = (System.nanoTime() - before) / 1e6
                if (ms > worst) { worst = ms; worstCase = "$language '$piece' state $state" }
                // A square law would take seconds for these 64 KiB.
                assertTrue(ms < 250, "$language '$piece' state $state: $ms ms for 64 KiB")
            }
        }
        println("worst 64 KiB line: %.1f ms, %s".format(worst, worstCase))
    }

    @Test
    fun `lines of a mebibyte`() {
        for (language in Language.entries) {
            val lexer = language.create()
            for (piece in listOf("x", "\"", "/*", "\${", "val x = f(1, \"a\") /* c */ ", "/[", "<a ", "r#\"", "$", "<<A ", "\"a\": ", "#")) {
                val line = piece.repeat((1 shl 20) / piece.length)
                val before = System.nanoTime()
                lexer.line(line, 0, line.length, 0, Runs().also { it.line(0) })
                val ms = (System.nanoTime() - before) / 1_000_000
                assertTrue(ms < 1500, "$language '$piece': $ms ms for 1 MiB")
            }
        }
    }

    @Test
    fun `very long lines stay plain and later ones keep the state`() {
        val result = Highlighter().highlight(Language.KOTLIN, "/* a\n" + "x".repeat(5000) + "\n*/ val")
        assertEquals(1, result.firstRun(2) - result.firstRun(1))
        assertEquals(Token.PLAIN, result.kind(result.firstRun(1)))
        assertEquals(Token.COMMENT, result.kind(result.firstRun(2)))
    }

    @Test
    fun `results are kept up to a bound, by content`() {
        val highlighter = Highlighter(capacity = 1000)
        val text = "val a = 1\n".repeat(40)
        val first = highlighter.highlight(Language.KOTLIN, text)
        assertSame(first, highlighter.highlight(Language.KOTLIN, String(text.toCharArray())))
        assertSame(first, highlighter.cached(Language.KOTLIN, text))
        assertNotSame(first, highlighter.highlight(Language.JAVA, text))
        highlighter.highlight(Language.GO, text)
        val inComment = highlighter.highlight(Language.KOTLIN, "/* a").state
        assertEquals(Token.VARIABLE, highlighter.highlight(Language.KOTLIN, "b").kind(0))
        assertEquals(Token.COMMENT, highlighter.highlight(Language.KOTLIN, "b", inComment).kind(0))
        // "Aa" and "BB" have the same hash.
        assertNotSame(highlighter.highlight(Language.KOTLIN, "Aa"), highlighter.highlight(Language.KOTLIN, "BB"))
        assertNull(highlighter.cached(Language.KOTLIN, text), "the oldest goes first")
        highlighter.highlight(Language.KOTLIN, "new", keep = false)
        assertNull(highlighter.cached(Language.KOTLIN, "new"))
        highlighter.highlight(Language.KOTLIN, "y".repeat(5000))
        assertNotNull(highlighter.cached(Language.KOTLIN, "BB"))
    }

    private fun runs(result: Highlight, line: Int, shift: Int): List<Any> = (0 until result.lineCount).flatMap { at ->
        (result.firstRun(at) until result.firstRun(at + 1)).map { Triple(at + line, result.end(it) + shift, result.kind(it)) }
    }

    private fun covers(text: String, result: Highlight) {
        val lines = text.split('\n')
        assertEquals(lines.size, result.lineCount)
        for ((line, content) in lines.withIndex()) {
            var from = result.lineStart(line)
            val end = from + content.length
            for (run in result.firstRun(line) until result.firstRun(line + 1)) {
                assertEquals(from, result.start(line, run))
                assertTrue(result.end(run) > from && result.kind(run) in 0 until Token.COUNT)
                from = result.end(run)
            }
            assertEquals(end, from)
        }
    }

    private fun garbage(random: Random, length: Int): String {
        val pieces = listOf(
            "\"", "'", "`", "\"\"\"", "'''", "/*", "*/", "//", "#", "--", "\${", "$", "{", "}", "(", ")", "[", "]", "<", ">", "</", "<script>", "</script>", "<style", "</style>",
            "<!--", "-->", "&lt;", "r#\"", "\"#", "R\"x(", ")x\"", "\\", "\n", "\n", "\n", " ", "  ", "\t", "a", "val", "if", "Name", "MAX", "f(", "1", "0x1F", "1.5e-3", ".", ":", ": ", "=",
            "<<EOF", "EOF", "\$x\$", "@a", "!", "%", "- ", "|", "\u0000", "é", "😀", "\uD83D", "‮", "\r", "é", " ",
        )
        val out = StringBuilder()
        while (out.length < length) out.append(pieces.random(random))
        return out.toString()
    }

    private companion object { const val SHORT = 1 shl 16 }
}
