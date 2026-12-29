package dev.terncode.feature.thread.model

/** An item as it stands on the screen: [offset] from the start of the list's room. */
internal class Standing(val index: Int, val key: Any, val offset: Int)

/** Item [index] is to stand at [offset]. */
internal data class Place(val index: Int, val offset: Int)

/**
 * Where the list has to stand so that what is read stays where it is, when earlier items come in above. Above the first item
 * stands a button, [above] high, which is the first one's only as long as it is the first: without this it would be the
 * button that stays, or what is read would move by its height. [grown]: how much more room an item has above its words in the
 * new list, which is how a first one changes. Null: nothing that is seen is in the new list.
 */
internal fun placeAfter(seen: List<Standing>, above: Int, newIndexOf: (Any) -> Int, grown: (oldIndex: Int, newIndex: Int) -> Int = { _, _ -> 0 }): Place? {
    for (s in seen) {
        val index = newIndexOf(s.key)
        if (index < 0) continue
        val content = s.offset + (if (s.index == 0) above else 0) - grown(s.index, index)
        return Place(index, if (index == 0) content - above else content)
    }
    return null
}
