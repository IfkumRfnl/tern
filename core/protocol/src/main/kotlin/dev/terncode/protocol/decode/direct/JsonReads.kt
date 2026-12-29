package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.model.TolerantEnum
import dev.terncode.protocol.model.Wire

// What the record readers ask of a [JsonReader], made from its own calls.

internal inline fun <T> JsonReader.list(element: () -> T): List<T> {
    if (isNull() || !firstElement()) return emptyList()
    val out = ArrayList<T>()
    do out.add(element()) while (moreElements())
    return out
}

/** The string under [key] of the object that comes next, which is not read yet. Null if it has no such key or no string there. */
internal fun JsonReader.stringAhead(key: Int): String? = ahead(key) {
    val quote = s.indexOf('"', at + 1)
    if (peek() != '"' || quote < 0) null else s.substring(at + 1, quote)
}

internal fun JsonReader.hasAhead(key: Int): Boolean = ahead(key) { true } == true

private inline fun <T> JsonReader.ahead(key: Int, read: () -> T): T? {
    peek()
    val start = at
    var found: T? = null
    var more = firstMember()
    while (more) {
        if (key() == key) {
            peek()
            found = read()
            break
        }
        skip()
        more = moreMembers()
    }
    goTo(start)
    return found
}

private const val SAFE_DIGITS = 16
private const val MAX_SAFE = 9_007_199_254_740_991L

/** A whole number that JavaScript can tell from its neighbours (T3 `NonNegativeInt`), or -1 and the value is passed over. */
internal fun JsonReader.sequenceOrMinusOne(): Long {
    peek()
    val start = at
    skip()
    if (at - start > SAFE_DIGITS || (s[start] == '0' && at - start > 1)) return -1
    var value = 0L
    for (i in start until at) {
        val d = s[i] - '0'
        if (d !in 0..9) return -1
        value = value * 10 + d
    }
    return if (value <= MAX_SAFE) value else -1
}

/** Without it nothing can be told about what came before and after. */
internal fun JsonReader.sequence(): Long = sequenceOrMinusOne().also { if (it < 0) fail("expected a sequence") }

/** [read], or null if it cannot be read: then it is passed over, and what follows is read as if it were not there. */
internal fun <T : Any> JsonReader.readable(read: () -> T): T? {
    peek()
    val start = at
    return try {
        read()
    } catch (_: RuntimeException) {
        goTo(start)
        skip()
        null
    }
}

/** Without the elements that cannot be read. Only for lists whose elements stand for themselves. */
internal fun <T : Any> JsonReader.readableList(element: () -> T): List<T> {
    if (isNull() || !firstElement()) return emptyList()
    val out = ArrayList<T>()
    do readable(element)?.let(out::add) while (moreElements())
    return out
}

/** `null` counts as empty. */
internal fun JsonReader.text(): String = stringOrNull().orEmpty()

/** Every record has its id; without one it is not a record. */
internal fun JsonReader.id(): String = idOrNull() ?: fail("expected an id")

internal fun JsonReader.idText(): String = idOrNull().orEmpty()

internal fun JsonReader.boolean(): Boolean = booleanOrNull() ?: false

internal fun JsonReader.intOrNull(): Int? = longOrNull()?.toInt()

internal fun JsonReader.int(): Int = longOrNull()?.toInt() ?: 0

internal fun JsonReader.longOrZero(): Long = longOrNull() ?: 0

internal fun <E> JsonReader.enum(codec: TolerantEnum<E>): E where E : Enum<E>, E : Wire = codec.of(text())
