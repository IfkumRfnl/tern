package dev.terncode.testing

/**
 * The sync core as the suites see it. A core starts empty and keeps its state for its whole life.
 *
 * Each call of [thread] or [shell] starts a **new subscription** to that stream over the state the core already has,
 * as after a reconnect. The [StreamUnderTest] of the subscription before it has ended: values that still arrive on it
 * must change nothing, and what it held back is dropped (T3: `threads.ts` `startAttempt`, `receiveItems`).
 */
interface CoreUnderTest {
    fun thread(threadId: String): StreamUnderTest

    fun shell(): StreamUnderTest
}

/**
 * One subscription.
 *
 * [view] is the canonical JSON view of VIEW.md, with sorted keys. On a thread stream, what arrives after the
 * subscription starts is held: it is invisible, and [cursor] does not count it, until `synchronized`. The shell holds
 * nothing (`shell.ts` `applyLocked`).
 */
interface StreamUnderTest {
    /** [value] is one stream value as raw JSON, exactly as it came off the wire. */
    fun receive(value: String)

    /** [page] is the body of one `/history` response. Only threads have history. */
    fun mergeHistoryPage(page: String)

    /** The sequence of the last applied value; 0 before any. */
    fun cursor(): Long

    fun view(): String
}

/**
 * Collapsed work ("Show 12 steps") is loaded with the same kind of page, but for one row. The seam the lead fixed has
 * no place for the row's id, so this is separate; a [StreamUnderTest] that can do it also implements this.
 */
interface WorkPagesUnderTest {
    fun mergeWorkPage(anchorItemId: String, page: String)
}
