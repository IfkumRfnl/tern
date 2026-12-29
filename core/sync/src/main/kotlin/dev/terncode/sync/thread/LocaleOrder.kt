package dev.terncode.sync.thread

/**
 * JavaScript's `localeCompare` for ids, which are ASCII: the root collation of ICU. Letters and digits compare first
 * without case; lower case goes first when that is all that differs. Not `java.text.Collator`, which differs between the
 * JVM and Android and passes over `-`. Anything beyond ASCII sorts after it by code unit.
 */
internal object LocaleOrder : Comparator<String> {
    private const val ORDER = "_-,;:!?.'\"()[]{}@*/\\&#%`^+<=>|~$0123456789"

    private val weights = IntArray(128).also { w ->
        ORDER.forEachIndexed { i, c -> w[c.code] = i + 1 }
        for (c in 'a'..'z') {
            w[c.code] = ORDER.length + 1 + (c - 'a')
            w[c.uppercaseChar().code] = w[c.code]
        }
    }

    private fun weight(c: Char): Int = if (c.code < 128) weights[c.code] else c.code

    override fun compare(a: String, b: String): Int {
        val end = minOf(a.length, b.length)
        for (i in 0 until end) {
            val difference = weight(a[i]) - weight(b[i])
            if (difference != 0) return difference
        }
        if (a.length != b.length) return a.length - b.length
        for (i in 0 until end) if (a[i] != b[i]) return b[i].compareTo(a[i])
        return 0
    }
}
