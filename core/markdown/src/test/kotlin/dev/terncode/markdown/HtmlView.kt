package dev.terncode.markdown

/**
 * The expected HTML of a specification example as a list of leaves, one line each: the quotes and items it is in
 * (with `*` where the marker is drawn), what it is, its text with styles. [View] writes our blocks the same way.
 * Knows nothing of our parser. Reads only the tidy HTML that the specifications print.
 */
internal class HtmlView(html: String) {
    private class Node(val tag: String, val attributes: Map<String, String>, val text: String) {
        val children = ArrayList<Node>()
    }

    private class Level(val name: String) { var opened = true }

    private val root = parse(html)
    private val path = ArrayList<Level>()
    private val out = ArrayList<String>()

    val lines: List<String> by lazy { flow(root); out }

    private fun parse(html: String): Node {
        val top = Node("", emptyMap(), "")
        val open = arrayListOf(top)
        for (match in TOKEN.findAll(html)) {
            val token = match.value
            when {
                token.startsWith("</") -> open.removeAt(open.size - 1)
                token.startsWith("<") -> {
                    val tag = checkNotNull(TAG.find(token)).groupValues[1].lowercase()
                    val attributes = ATTRIBUTE.findAll(token).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
                    val node = Node(tag, attributes, "")
                    open.last().children += node
                    if (tag !in VOID) open += node
                }
                else -> open.last().children += Node("#", emptyMap(), unescape(token))
            }
        }
        return top
    }

    private fun flow(node: Node) {
        val pending = ArrayList<Node>()
        for (child in node.children) {
            if (child.tag in INLINE) { pending += child; continue }
            paragraph(pending)
            block(child)
        }
        paragraph(pending)
    }

    private fun paragraph(pending: ArrayList<Node>) {
        val text = inline(pending)
        pending.clear()
        if (text.isNotEmpty()) emit("p $text")
    }

    private fun block(node: Node) {
        when (node.tag) {
            "p" -> emit("p " + inline(node.children))
            "blockquote" -> inside("Q", node)
            "ul", "ol" -> {
                var number = node.attributes["start"]?.toLong() ?: 1
                for (item in node.children) if (item.tag == "li") inside(itemName(node, item, number++), item)
            }
            "pre" -> code(node.children.single())
            "hr" -> emit("hr")
            "table" -> table(node)
            else -> {
                check(node.tag.length == 2 && node.tag[0] == 'h') { node.tag }
                emit("${node.tag} " + inline(node.children))
            }
        }
    }

    private fun itemName(list: Node, item: Node, number: Long): String {
        val first = item.children.firstOrNull { it.tag != "#" || it.text.isNotBlank() }
        val box = if (first?.tag == "p") first.children.firstOrNull() else first
        if (box?.tag == "input") return if ("checked" in box.attributes) "X" else "T"
        return if (list.tag == "ol") "O$number" else "B"
    }

    private fun inside(name: String, node: Node) {
        val before = out.size
        path += Level(name)
        flow(node)
        if (out.size == before) emit("p ")
        path.removeAt(path.size - 1)
    }

    private fun code(node: Node) {
        val text = node.children.joinToString("") { it.text }
        val lines = text.count { it == '\n' }
        val language = node.attributes["class"]?.removePrefix("language-").orEmpty()
        emit("code[$language,$lines] ${text.removeSuffix("\n")}")
    }

    private fun table(node: Node) {
        val rows = node.children.filter { it.tag == "thead" || it.tag == "tbody" }.flatMap { it.children }.filter { it.tag == "tr" }
            .map { row -> row.children.filter { it.tag == "th" || it.tag == "td" } }
        val aligns = rows[0].joinToString(",") { it.attributes["align"] ?: "none" }
        emit("table[$aligns] " + rows.joinToString(" / ") { row -> row.joinToString(" | ") { inline(it.children) } })
    }

    private fun emit(what: String) {
        out += path.joinToString("") { it.name + (if (it.opened) "* " else " ") } + what
        for (level in path) level.opened = false
    }

    private fun inline(nodes: List<Node>): String {
        val styled = Styled()
        for (node in nodes) collect(node, emptyList(), styled)
        return styled.done()
    }

    private fun collect(node: Node, styles: List<String>, out: Styled) {
        when (node.tag) {
            "#" -> out.add(node.text.replace("\n", " "), styles)
            "br" -> out.add("\n", styles)
            "input" -> Unit
            "img" -> out.add(
                node.attributes["alt"].orEmpty().ifEmpty { "￼" },
                styles + link("img", node.attributes["src"], node.attributes["title"]),
            )
            "code" -> out.add(node.children.joinToString("") { it.text }, styles + "c")
            "a" -> node.children.forEach { collect(it, styles + link("a", node.attributes["href"], node.attributes["title"]), out) }
            else -> node.children.forEach { collect(it, styles + checkNotNull(STYLE[node.tag]) { node.tag }, out) }
        }
    }

    internal companion object {
        private val TOKEN = Regex("<[^>]*>|[^<]+")
        private val TAG = Regex("</?([A-Za-z0-9]+)")
        private val ATTRIBUTE = Regex("([a-z]+)=\"([^\"]*)\"")
        private val VOID = setOf("br", "hr", "img", "input")
        private val STYLE = mapOf("strong" to "b", "em" to "i", "del" to "s")
        private val INLINE = setOf("#", "br", "img", "code", "a", "input") + STYLE.keys

        fun link(name: String, href: String?, title: String?) = "$name(${decode(href.orEmpty())}${if (title == null) "" else " $title"})"

        fun unescape(text: String) = text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")

        /** Both sides are compared without percent escapes: the HTML escapes what our tree keeps as written. */
        fun decode(url: String): String {
            val bytes = java.io.ByteArrayOutputStream()
            var at = 0
            while (at < url.length) {
                val hex = if (url[at] == '%' && at + 2 < url.length) url.substring(at + 1, at + 3).toIntOrNull(16) else null
                if (hex != null) { bytes.write(hex); at += 3; continue }
                val char = url.codePointAt(at)
                bytes.write(String(Character.toChars(char)).toByteArray())
                at += Character.charCount(char)
            }
            return bytes.toString(Charsets.UTF_8)
        }
    }
}

/** Joins neighbouring pieces of one style. */
internal class Styled {
    private val pieces = ArrayList<Pair<String, StringBuilder>>()

    fun add(text: String, styles: List<String>) {
        if (text.isEmpty()) return
        val name = styles.toSortedSet().joinToString(",")
        // A line break hides the spaces around it.
        if (pieces.lastOrNull()?.first == name) pieces.last().second.append(text) else pieces += name to StringBuilder(text)
    }

    fun done(): String {
        val text = pieces.joinToString("") { (name, text) -> if (name.isEmpty()) "$text" else "{$name:$text}" }
        return text.replace(Regex("\n +"), "\n").trim(' ', '\n')
    }
}
