package dev.terncode.markdown

/** Our blocks in the notation of [HtmlView]. The chunks of one code block or table become one line again. */
internal object View {
    fun of(blocks: List<Block>): List<String> {
        val out = ArrayList<String>()
        var at = 0
        while (at < blocks.size) {
            val block = blocks[at]
            val group = when (block) {
                is CodeChunk -> blocks.subList(at, blocks.size).takeWhile { it is CodeChunk && it.fence.group == block.fence.group }
                is TableChunk -> blocks.subList(at, blocks.size).takeWhile { it is TableChunk && it.group == block.group }
                else -> listOf(block)
            }
            out += path(block.frame) + one(block, group)
            at += group.size
        }
        return out
    }

    private fun path(frame: Frame) = (0 until frame.depth).joinToString("") { level ->
        val name = when (frame.kind(level)) {
            LevelKind.QUOTE -> "Q"
            LevelKind.BULLET -> "B"
            LevelKind.ORDERED -> "O${frame.number(level)}"
            LevelKind.TASK_OPEN -> "T"
            LevelKind.TASK_DONE -> "X"
        }
        name + if (frame.opens(level)) "* " else " "
    }

    private fun one(block: Block, group: List<Block>): String = when (block) {
        is Paragraph -> "p ${text(block.text)}"
        is Heading -> "h${block.level} ${text(block.text)}"
        is Rule -> "hr"
        is HtmlText -> "html ${block.text}"
        is ImageBlock -> "image ${HtmlView.link("img", block.target.href, block.target.title)} ${block.alt}"
        is CodeChunk -> {
            val chunks = group.map { it as CodeChunk }
            val language = block.fence.info.trim().split(' ', '\t').first()
            "code[$language,${chunks.sumOf { it.part.lines }}] ${chunks.joinToString("\n") { it.text }}"
        }
        is TableChunk -> {
            val rows = listOf(block.head.cells) + group.flatMap { (it as TableChunk).rows }
            val aligns = block.head.aligns.joinToString(",") { it.name.lowercase() }
            "table[$aligns] " + rows.joinToString(" / ") { row -> (0 until block.head.columns).joinToString(" | ") { text(row[it]) } }
        }
    }

    fun text(text: RichText): String {
        val out = Styled()
        for (run in 0 until text.runCount) out.add(text.text.substring(text.start(run), text.end(run)), styles(text.style(run), text.target(run)))
        return out.done()
    }

    private fun styles(bits: Int, target: Target?): List<String> = buildList {
        if (bits and Style.STRONG != 0) add("b")
        if (bits and Style.EMPHASIS != 0) add("i")
        if (bits and Style.STRIKE != 0) add("s")
        if (bits and Style.CODE != 0) add("c")
        if (bits and Style.HTML != 0) add("html")
        if (bits and Style.MENTION != 0) add("mention")
        if (target != null) add(HtmlView.link(if (bits and Style.IMAGE != 0) "img" else "a", target.href, target.title))
        target?.link?.let { add(HtmlView.link("a", it.href, it.title)) }
    }

    /** What must hold for any document: runs cover the text, neighbours differ, keys are unique, chunks are in order. */
    fun check(blocks: List<Block>) {
        val keys = HashSet<Long>()
        for (block in blocks) {
            check(keys.add(block.key)) { "key ${block.key} twice" }
            when (block) {
                is Paragraph -> check(block.text)
                is Heading -> check(block.text)
                is CodeChunk -> check(block.part.lines <= Limits.CHUNK_LINES || block.fence.kind != CodeKind.CODE)
                is TableChunk -> {
                    check(block.rows.size <= Limits.CHUNK_LINES && block.rows.size == block.part.lines)
                    for (row in block.rows) for (column in 0 until row.size) check(row[column])
                }
                else -> Unit
            }
        }
    }

    private fun check(text: RichText) {
        var from = 0
        for (run in 0 until text.runCount) {
            check(text.start(run) == from && text.end(run) > from)
            if (run > 0) check(text.style(run) != text.style(run - 1) || text.target(run) !== text.target(run - 1))
            from = text.end(run)
        }
        check(from == text.text.length)
    }
}
