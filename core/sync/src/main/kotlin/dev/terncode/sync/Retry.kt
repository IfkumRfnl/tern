// Ported from T3 Code packages/client-runtime/src/rpc/client.ts (subscriptionRetryDelay) at 58a4e59 (MIT, see NOTICE).
package dev.terncode.sync

private const val BASE_MILLIS = 250L
private const val MAX_MILLIS = 30_000L

internal fun retryDelay(retries: Int): Long = minOf(BASE_MILLIS shl minOf(retries, 10), MAX_MILLIS)
