package dev.terncode.nav

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * One place on the stack. [id] never comes twice, so a screen that is opened again is a new one. [shown] and [leaving]
 * are kept by the host while it moves the screen. [inPlace]: it takes the place of the one before it and does not move.
 */
@Stable
class BackEntry<T> internal constructor(val id: Int, val value: T, val inPlace: Boolean = false) {
    /** It covers what is below it: it has arrived and no gesture holds it. */
    var settled by mutableStateOf(false)
}

/**
 * The one back stack of the app. The root never leaves. A popped entry stays in [entries] until the host has moved it
 * out and calls [gone]; it is no longer part of [size] and [top] by then. Main thread.
 */
@Stable
class BackStack<T>(root: T) {
    private var next = 0
    private val all = mutableStateListOf(BackEntry(next++, root).apply { settled = true })
    private val leaving = mutableStateListOf<BackEntry<T>>()

    /** In drawing order, with the ones on their way out. */
    val entries: List<BackEntry<T>> get() = all

    /** The ones that are not on their way out. */
    val staying: List<BackEntry<T>> get() = all.filter { it !in leaving }
    val top: BackEntry<T> get() = all.last { it !in leaving }
    val size: Int get() = all.size - leaving.size
    val canPop: Boolean get() = size > 1

    fun isLeaving(e: BackEntry<T>): Boolean = e in leaving

    /** Opens [value], unless it is what is in front already (a second tap on the same row). */
    fun push(value: T, inPlace: Boolean = false): Boolean {
        if (top.value == value) return false
        all += BackEntry(next++, value, inPlace)
        return true
    }

    /** [value] is the only one above the root, at once. */
    fun show(value: T) {
        if (size == 2 && top.value == value) return
        while (all.size > 1) all.removeAt(all.lastIndex)
        leaving.clear()
        all += BackEntry(next++, value).apply { settled = true }
    }

    /** Takes [value] away without a motion. */
    fun remove(value: T) {
        val e = all.lastOrNull { it.value == value } ?: return
        if (e === all.first()) return
        leaving -= e
        all -= e
    }

    /** One back. The entry is returned so the host can move it out. Null at the root. */
    fun pop(): BackEntry<T>? {
        if (!canPop) return null
        return top.also {
            it.settled = false
            leaving += it
        }
    }

    fun gone(e: BackEntry<T>) {
        if (leaving.remove(e)) all -= e
    }

    /** Whether the entry at [index] of [entries] can be seen: nothing settled stands above it. */
    fun isVisible(index: Int): Boolean = (index + 1..all.lastIndex).none { all[it].settled }

    /** After the process came back: what was on the stack above the root. */
    fun restore(values: List<T>) {
        if (size > 1) return
        values.forEach { all += BackEntry(next++, it).apply { settled = true } }
    }
}
