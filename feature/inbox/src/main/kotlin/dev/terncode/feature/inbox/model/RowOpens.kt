package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable

/**
 * How often the user opens a thread, as the server keeps it for search (T3 `OrchestrationV2ThreadOpens`): [score] counts opens,
 * decayed up to [at] (`scoredAt`, else `openedAt`), in epoch ms.
 */
@Immutable
data class RowOpens(val score: Double, val at: Long)
