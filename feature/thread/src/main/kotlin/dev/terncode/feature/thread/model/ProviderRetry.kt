// Ported from T3 Code packages/client-runtime/src/work-log/presentation.ts (`providerErrorPresentation`) at bd8b92385
// (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.RawJson
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** How often the provider was tried again after an error (`OrchestrationV2ProviderRetry`). */
internal class ProviderRetry(private val attempt: Long, private val most: Long?, private val delayMs: Long?) {
    /** "Retrying provider (2/5): Overloaded. Retrying in 1.5s." */
    fun words(status: ItemStatus, limit: Boolean, message: String): String {
        val label = label(status, limit)
        val wait = if (status == ItemStatus.Running && delayMs != null && delayMs > 0) "Retrying in ${wait(delayMs)}." else ""
        val detail = listOf(message.trim(), wait).filter { it.isNotEmpty() }.joinToString(" ")
        return if (detail.isEmpty()) label else "$label: $detail"
    }

    fun label(status: ItemStatus, limit: Boolean): String {
        val progress = if (most == null) "$attempt" else "$attempt/$most"
        val retries = "$progress ${if (attempt == 1L) "retry" else "retries"}"
        return when (status) {
            ItemStatus.Running -> "Retrying provider ($progress)"
            ItemStatus.Completed -> "Provider recovered ($retries)"
            ItemStatus.Failed -> if (limit) "Usage limit reached after $retries" else "Provider error after $retries"
            else -> "Provider retry stopped ($progress)"
        }
    }

    private fun wait(ms: Long) =
        if (ms < 1000) "${ms}ms" else "${BigDecimal(ms).movePointLeft(3).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()}s"

    companion object {
        /** Null without a retry, or for one that cannot be read. */
        fun of(raw: RawJson?): ProviderRetry? {
            val o = raw?.let { runCatching { it.parse() }.getOrNull() } as? JsonObject ?: return null
            fun number(key: String) = (o[key] as? JsonPrimitive)?.longOrNull
            return ProviderRetry(number("attempt") ?: return null, number("maxAttempts"), number("retryDelayMs"))
        }
    }
}
