package dev.terncode.feature.thread.view

import dev.terncode.feature.thread.model.LineOrder

/** The action of a line at the end of the thread: stop its background work, wake it, un-settle it, dismiss its wake. */
data class LineAction(val order: LineOrder) : ThreadAction
