package dev.terncode.spike.s4

import kotlin.random.Random

/**
 * Deterministic invented content. Row i depends only on the seed and i, so every variant renders the same thread and
 * rows can be generated in parallel. About 5% of words carry digits, so the platform's word cache does not hit always.
 */
internal class Synth(private val seed: Int) {
    private val words = WORDS.split(' ')

    private fun rnd(i: Int) = Random(seed * 1_000_003L + i)

    private fun Random.word(): String = words[nextInt(words.size)].let { if (nextInt(20) == 0) "$it${nextInt(999)}" else it }

    private fun Random.ident(): String =
        words[nextInt(words.size)] + words[nextInt(words.size)].replaceFirstChar { it.uppercaseChar() }

    private fun Random.sentence(markup: Boolean): String {
        val n = nextInt(7, 17)
        val sb = StringBuilder()
        for (k in 0 until n) {
            if (k > 0) sb.append(' ')
            val w = word()
            sb.append(
                when (if (markup) nextInt(14) else 14) {
                    0 -> "`${ident()}`"
                    1 -> "**$w ${word()}**"
                    2 -> if (nextInt(4) == 0) "[$w](https://example.invalid/$w)" else w
                    else -> w
                },
            )
        }
        sb[0] = sb[0].uppercaseChar()
        return sb.append('.').toString()
    }

    private fun Random.paragraph() = (0 until nextInt(1, 5)).joinToString(" ") { sentence(true) }

    private fun Random.list(): String {
        val ordered = nextBoolean()
        return (1..nextInt(3, 9)).joinToString("\n") { (if (ordered) "$it. " else "- ") + sentence(true) }
    }

    private fun Random.table(): String {
        val cols = nextInt(2, 5)
        val sb = StringBuilder()
        for (r in 0..nextInt(3, 8)) {
            sb.append((0 until cols).joinToString(" | ", "| ", " |\n") { (0..nextInt(2)).joinToString(" ") { word() } })
            if (r == 0) sb.append("|---|---|\n")
        }
        return sb.toString().trimEnd()
    }

    private fun Random.codeLine(): String {
        val pad = "    ".repeat(nextInt(0, 4))
        return pad + when (nextInt(9)) {
            0 -> "// ${sentence(false)}"
            1 -> "fun ${ident()}(${ident()}: Int, ${ident()}: String): Boolean {"
            2 -> "val ${ident()} = ${ident()}(${nextInt(5000)}, \"${word()} ${word()}\")"
            3 -> "if (${ident()} != null && ${ident()} >= ${nextInt(100)}) return ${ident()}"
            4 -> "when (${ident()}) { is ${ident()} -> ${ident()}.${ident()}() }"
            5 -> "return ${ident()}.copy(${ident()} = ${ident()}, ${ident()} = \"${ident()}\")"
            6 -> "}"
            7 -> ""
            else -> "${ident()}.${ident()}(${ident()})"
        }
    }

    private fun Random.code(lines: Int) = (0 until lines).joinToString("\n", "```kotlin\n", "\n```") { codeLine() }

    private fun Random.diff(lines: Int) = (0 until lines).joinToString("\n", "```diff\n", "\n```") {
        (when (nextInt(5)) { 0 -> "+" 1 -> "-" else -> " " }) + codeLine()
    }

    private fun Random.message(): String = buildString {
        if (nextInt(6) == 0) append(if (nextBoolean()) "# " else "## ").append(word()).append(' ').append(word()).append("\n\n")
        for (k in 0..nextInt(0, 4)) {
            if (k > 0) append("\n\n")
            append(paragraph())
        }
        if (nextInt(5) == 0) append("\n\n").append(code(nextInt(4, 12)))
    }

    /** Weights: prose 32, user 10, list 12, table 5, work 16, code 10, diff 7, image 8. */
    fun row(i: Int): Row {
        val r = rnd(i)
        val k = r.nextInt(100)
        return when {
            k < 32 -> Row.Md(r.message())
            k < 42 -> Row.User((0..r.nextInt(3)).joinToString(" ") { r.sentence(false) })
            k < 54 -> Row.Md(r.paragraph() + "\n\n" + r.list())
            k < 59 -> Row.Md(r.table())
            k < 75 -> Row.Work("▸ Worked ${r.nextInt(1, 9)}m ${r.nextInt(60)}s · ${r.nextInt(2, 40)} steps · ${r.nextInt(1, 9)} files")
            k < 85 -> Row.Md(r.code(r.nextInt(8, 121)))
            k < 92 -> Row.Md(r.diff(r.nextInt(10, 81)))
            else -> Row.Image(r.nextInt(120, 280), IMAGES[r.nextInt(IMAGES.size)])
        }
    }

    /** One markdown message of at least [bytes] ASCII characters, cut to exactly that. */
    fun streamText(bytes: Int): String {
        val r = rnd(-1)
        val sb = StringBuilder(bytes + 8000)
        while (sb.length < bytes) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(
                when (r.nextInt(10)) {
                    in 0..4 -> r.message()
                    in 5..6 -> r.list()
                    7 -> r.table()
                    8 -> r.code(r.nextInt(10, 90))
                    else -> "## ${r.word()} ${r.word()}"
                },
            )
        }
        return sb.substring(0, bytes)
    }

    fun codeFile(lines: Int): String = rnd(-2).code(lines)

    private companion object {
        val IMAGES = intArrayOf(0xFF1B2438.toInt(), 0xFF16291F.toInt(), 0xFF2C2212.toInt(), 0xFF251D36.toInt())
        const val WORDS = "anchor apply batch before block branch buffer build cache carry change channel check chunk " +
            "client close commit cursor decode defer delta draft drain draw edge emit event every fetch field file " +
            "filter first flush frame gather grid group handle harbor hash hold index inner input item join keep label " +
            "lane layout ledger level limit line list local lock loop margin marker measure merge message metric mode " +
            "model move native next node offset only open order outbox output owner page paint parse patch path phase " +
            "pixel plan point pool probe proof queue range read record replay reply rest retry river row rule run scan " +
            "scope screen scroll sequence server session shape shell signal slice socket source span split stable " +
            "stage state step stream sync table tail task thread tick tide timeline token total trace tree trim turn " +
            "update value view wait watch where while window with write yield zone the and for that this from into " +
            "over when then under after again because should could would there their about other"
    }
}

internal sealed interface Row {
    class Md(val text: String) : Row
    class User(val text: String) : Row
    class Work(val text: String) : Row
    class Image(val heightDp: Int, val color: Int) : Row
}

/** Rows to lazy items: one item per block, code in pieces of [chunk] lines. 0 keeps one item per row. */
internal fun itemsFor(row: Row, index: Int, chunk: Int): List<Item> {
    val blocks: List<Block> = when (row) {
        is Row.User -> listOf(UserBlock(RichText.plain(row.text)))
        is Row.Work -> listOf(WorkBlock(RichText.plain(row.text)))
        is Row.Image -> listOf(ImageBlock(row.heightDp, row.color))
        is Row.Md -> {
            val out = ArrayList<Block>()
            Splitter(if (chunk == 0) Int.MAX_VALUE else chunk, index * 100_000).parse(row.text, Mark.START, out)
            if (chunk == 0) listOf(whole(out)) else out
        }
    }
    return blocks.mapIndexed { k, b -> Item(index.toLong() shl 20 or k.toLong(), b) }
}

private fun whole(blocks: List<Block>): Block =
    blocks.singleOrNull()?.takeIf { it is CodeBlock } ?: TextBlock(Role.BODY, assemble(blocks))
