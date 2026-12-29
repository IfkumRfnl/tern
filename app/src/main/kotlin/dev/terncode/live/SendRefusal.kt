// Refusing a send whose access the organisation denies follows T3 Code apps/mobile/src/state/threadOutboxDelivery.ts
// (sendQueuedMessage and the creation path: managedRuntimeModeDenial before the message goes) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.composer.model.RunSettings

/**
 * Why a tap on send keeps the words: the machine would refuse the model ([model], T3 `isModelSelectionUnavailable`), or the
 * organisation's ceiling is below the access the message would run with. T3 hands such a message back before it goes, with the
 * reason; the provider's own limits only grey the picker there, and so here.
 */
internal object SendRefusal {
    /** T3 threadOutboxDelivery.ts: an archived thread's message is handed back, not sent for the machine to refuse. */
    const val ARCHIVED = "Archived threads can't receive messages. Unarchive the thread to send this."

    fun of(backend: Backend, environmentId: String, run: RunSettings, model: String?): String? =
        model ?: AccessLimits.managed(backend.calls(environmentId).config.value["managedPolicy"])[run.access]
}
