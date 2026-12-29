// An archive's folders as a tree, ported from T3 Code packages/client-runtime/src/zip/zipTree.ts (buildZipTree,
// flattenZipTree, zipFolderLabel) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.files

import dev.terncode.calls.foldSearchText

/** A folder ([item] null) or a file. [label]: a folder that holds only a folder is one row with it, `src/main/java`. */
internal class ZipNode(val path: String, val label: String, val item: ZipItem?, val children: List<ZipNode>) {
    val files: Int = if (item != null) 1 else children.sumOf { it.files }
}

internal class ZipRow(val node: ZipNode, val depth: Int)

private class Growing(val path: String, val name: String, val item: ZipItem?) {
    val children = LinkedHashMap<String, Growing>()

    fun done(): ZipNode {
        var at = this
        var label = name
        while (at.path.isNotEmpty() && at.item == null && at.children.size == 1) {
            val only = at.children.values.first()
            if (only.item != null) break
            at = only
            label = "$label/${only.name}"
        }
        return ZipNode(at.path, label, at.item, at.children.values.sortedWith(compareBy<Growing> { it.item != null }.thenComparator { a, b -> byNumbers(a.name, b.name) }).map { it.done() })
    }
}

/** Folders first, then by name: `a2` before `a10`. */
internal fun zipTree(items: List<ZipItem>): List<ZipNode> {
    val root = Growing("", "", null)
    for (e in items) {
        val parts = e.name.split('/').filter { it.isNotEmpty() }
        var at = root
        parts.forEachIndexed { i, part ->
            val leaf = i == parts.lastIndex
            at = at.children.getOrPut(if (leaf) part else "$part/") { Growing(if (at.path.isEmpty()) part else "${at.path}/$part", part, if (leaf) e else null) }
        }
    }
    return root.done().children
}

/** The rows on screen. With a [query] every folder that holds a match is open, whatever is in [closed]. */
internal fun zipRows(nodes: List<ZipNode>, closed: Set<String>, query: String): List<ZipRow> {
    val q = foldSearchText(query.trim())
    val out = ArrayList<ZipRow>()
    fun add(n: ZipNode, depth: Int): Boolean {
        if (n.item != null) return (q.isEmpty() || foldSearchText(n.item.name).contains(q)).also { if (it) out += ZipRow(n, depth) }
        val start = out.size
        out += ZipRow(n, depth)
        var any = q.isEmpty()
        if (q.isNotEmpty() || n.path !in closed) for (c in n.children) if (add(c, depth + 1)) any = true
        if (!any) while (out.size > start) out.removeAt(out.lastIndex)
        return any
    }
    for (n in nodes) add(n, 0)
    return out
}

/** `a/b/c/d` as `a/…/c/d`: the ends say where it is. */
internal fun zipFolderLabel(label: String): String {
    val parts = label.split('/')
    return if (parts.size > 3) "${parts.first()}/…/${parts[parts.size - 2]}/${parts.last()}" else label
}

/** Case aside, and digits as the number they write. */
internal fun byNumbers(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i].isDigit() && b[j].isDigit()) {
            val x = a.substring(i).takeWhile { it.isDigit() }
            val y = b.substring(j).takeWhile { it.isDigit() }
            val m = x.trimStart('0')
            val n = y.trimStart('0')
            val by = if (m.length != n.length) m.length - n.length else m.compareTo(n)
            if (by != 0) return by
            i += x.length
            j += y.length
        } else {
            val by = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
            if (by != 0) return by
            i++
            j++
        }
    }
    return ((a.length - i) - (b.length - j)).let { if (it != 0) it else a.compareTo(b) }
}
