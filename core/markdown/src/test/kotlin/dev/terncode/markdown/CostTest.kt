package dev.terncode.markdown

import com.sun.management.ThreadMXBean
import dev.terncode.markdown.highlight.Highlighter
import dev.terncode.markdown.highlight.Language
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

/**
 * Time and allocated bytes on this PC, written to build/timings.txt. Only bytes are checked: they are the same on
 * every run, and time follows them.
 */
// The slow tier (tasks/README.md): runs only with `-Pslow`.
@EnabledIfSystemProperty(named = "tern.slow", matches = "true")
@Timeout(240)
class CostTest {
    private val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
    private val report = StringBuilder()

    private class Cost(val micros: Double, val p95: Double, val bytes: Long)

    /** The middle of [rounds] runs; [setUp] is not counted. */
    private fun <T> cost(rounds: Int, setUp: (Int) -> T, work: (T) -> Any?): Cost {
        val times = LongArray(rounds)
        val bytes = LongArray(rounds)
        for (round in 0 until rounds) {
            val input = setUp(round)
            val bytesBefore = threads.currentThreadAllocatedBytes
            val before = System.nanoTime()
            sink = work(input)
            times[round] = System.nanoTime() - before
            bytes[round] = threads.currentThreadAllocatedBytes - bytesBefore
        }
        times.sort()
        bytes.sort()
        return Cost(times[rounds / 2] / 1000.0, times[rounds * 95 / 100] / 1000.0, bytes[rounds / 2])
    }

    private var sink: Any? = null

    private fun line(name: String, cost: Cost) {
        report.append("%-58s %10.1f us  p95 %10.1f us %12d bytes%n".format(name, cost.micros, cost.p95, cost.bytes))
    }

    @Test
    fun `what things cost`() {
        fullParse()
        val ratio = updates()
        highlight()
        print(report)
        File(checkNotNull(System.getProperty("tern.timings.file"))).apply { parentFile.mkdirs() }.writeText(report.toString())
        for ((tail, value) in ratio) assertTrue(value < 1.3, "an update in $tail allocates $value times as much in 500 KB as in 5 KB")
    }

    private fun fullParse() {
        val text = Documents(Random(3)).message(50_000)
        cost(300, {}) { Markdown.parse(text) }
        line("full parse, 50 KB, ${Markdown.parse(text).size} blocks", cost(200, {}) { Markdown.parse(text) })
    }

    /** 50 characters more, at 5, 50 and 500 KB, while the end is in different things. */
    private fun updates(): Map<String, Double> {
        val tails = mapOf(
            "a paragraph" to ("" to "words that go on and on with `code` and **bold** in a "),
            "a fence" to ("```kotlin\n" to "    val item = list[index] // the item at this ix\n"),
            "a table" to ("| a | b |\n|---|---|\n" to "| some words in a cell | `code` and more words |\n"),
            "a list" to ("1. first\n" to "2. a point that is made in about fifty characters\n"),
            "a list in a quote" to ("> - first\n" to "> - a point that is made in fifty characters or so\n"),
        )
        val ratios = HashMap<String, Double>()
        for ((name, tail) in tails) {
            var small = 0L
            for (size in listOf(5_000, 50_000, 500_000)) {
                val head = Documents(Random(4)).message(size) + "\n\n" + tail.first
                val texts = Array(PERIOD + 1) { head + tail.second.repeat(it + 2) }
                for (hint in listOf(false, true)) {
                    val measured = update(texts, hint)
                    line("update in $name, ${size / 1000} KB${if (hint) ", prefix known" else ""}", measured)
                    if (size == 5_000 && hint) small = measured.bytes
                    if (size == 500_000 && hint) ratios[name] = measured.bytes.toDouble() / small
                }
            }
        }
        return ratios
    }

    private fun update(texts: Array<String>, hint: Boolean): Cost {
        repeat(3) { run(texts, hint) }
        return run(texts, hint)
    }

    private fun run(texts: Array<String>, hint: Boolean): Cost {
        val stream = MarkdownStream()
        return cost(ROUNDS, { round ->
            // Over and over from the same point, so that the paragraph does not become the message.
            if (round % PERIOD == 0) stream.update("").also { stream.update(texts[0]) }
            round % PERIOD
        }) { at -> stream.update(texts[at + 1], if (hint) texts[at].length else 0) }
    }

    private fun highlight() {
        for (language in Language.entries) {
            val sample = (SAMPLES[language] ?: continue).trim('\n').split('\n')
            val chunks = (0 until 2000).map { sample[it % sample.size] }.chunked(Limits.CHUNK_LINES) { it.joinToString("\n") }
            val work = {
                val highlighter = Highlighter(0)
                var state = 0
                for (chunk in chunks) state = highlighter.highlight(language, chunk, state, keep = false).state
                state
            }
            cost(60, {}) { work() }
            line("highlight $language, 2000 lines, ${chunks.sumOf { it.length } / 1000} KB", cost(60, {}) { work() })
        }
    }

    private companion object {
        const val ROUNDS = 400
        const val PERIOD = 20
        val SAMPLES = mapOf(
            Language.KOTLIN to "/** Applies [event]. */\nfun apply(event: Event, now: Long = 0L): State {\n    val next = \"a \${event.id} b\" // done\n    if (next.isEmpty()) return State.EMPTY\n}",
            Language.SCRIPT to "export async function load(id: string): Promise<Item> {\n  const res = await fetch(`/api/\${id}?x=1`); // get\n  if (!res.ok) throw new Error('no');\n  return <Row key=\"a\">{res}</Row>;\n}",
            Language.JSON to "{\n  \"name\": \"value\",\n  \"list\": [1, 2.5, true, null],\n  \"inner\": { \"a\": \"b\" }\n}",
            Language.PYTHON to "@app.get('/x')\ndef load(self, item: str = None) -> dict:\n    \"\"\"Doc.\"\"\"\n    return {'a': f\"{item}\", 'n': 10_000}  # end",
            Language.SHELL to "if [ -n \"\$NAME\" ]; then\n  echo \"hello \${NAME}\" | grep -v 'x' > out.txt # write\nfi",
            Language.RUST to "#[derive(Debug)]\npub fn load<'a>(id: &'a str) -> Result<Item, Error> {\n    println!(\"x {}\", id); // say\n    Ok(Item::new(0x1F, r#\"raw\"#))\n}",
            Language.GO to "func Load(id string) (*Item, error) {\n\tif id == \"\" { return nil, errors.New(`no id`) } // no\n\treturn &Item{ID: id, N: 10}, nil\n}",
            Language.C to "#include <stdio.h>\nstatic int load(const char *id, size_t n) {\n    if (!id) return -1; /* none */\n    printf(\"%s %d\\n\", id, 0x1F);\n}",
            Language.JAVA to "@Override\npublic List<String> load(String id) throws IOException {\n    return id == null ? null : List.of(\"a\", id); // both\n}",
            Language.YAML to "name: build\non: [push]\njobs:\n  - run: \"./gradlew test\" # go\n    with: { a: true, n: 10 }",
            Language.TOML to "[versions]\nkotlin = \"2.4.21\" # now\nlist = [1, 2, true]\ndate = 2026-01-01",
            Language.HTML to "<div class=\"a b\" id='c'>\n  <p>text &amp; more</p>\n  <script>const a = 1;</script>\n</div>",
            Language.CSS to ".row > a:hover {\n  color: #fff; /* white */\n  margin: 0 auto 1.5rem;\n  width: calc(100% - 2px);\n}",
            Language.SQL to "SELECT a, count(*) AS n FROM items -- all\nWHERE a = 'x' AND b > 10\nGROUP BY a ORDER BY n DESC;",
            Language.DIFF to "@@ -1,2 +1,2 @@\n-    old line of code\n+    new line of code\n     same line of code",
        )
    }
}
