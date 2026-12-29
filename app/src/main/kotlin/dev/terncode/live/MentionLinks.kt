// The machines an environment links to, for `@`, follow T3 Code apps/mobile/src/state/peerLinks.ts (useLinkedEnvironments),
// packages/client-runtime/src/linkRequest.ts (offersLinkedEnvironments, linkedEnvironmentNames) and
// packages/client-runtime/src/composerThreadItems.ts (matchComposerEnvironmentItems: paired first, then linked-only) at 2fe9f932
// (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.list
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.feature.settings.linksOn
import java.util.concurrent.ConcurrentHashMap

/**
 * The machines each paired machine is linked to, by id and name, as `peerLinks.names` said them last. Asked once a minute at most
 * and only while the machine offers links; none otherwise. Any thread.
 */
internal class MentionLinks(private val calls: (String) -> MachineCalls, private val now: () -> Long = System::currentTimeMillis) {
    private class Read(val at: Long, val links: List<Pair<String, String>>)

    private val reads = ConcurrentHashMap<String, Read>()

    /** What is known now; [fresh] is false when it should be asked again. */
    fun known(environmentId: String): Pair<List<Pair<String, String>>, Boolean> {
        val read = reads[environmentId]
        return (read?.links.orEmpty()) to (read != null && now() - read.at < FRESH_MILLIS)
    }

    /** Asks the machine; an answer that is no answer keeps what was known. */
    suspend fun ask(environmentId: String): List<Pair<String, String>> {
        val machine = calls(environmentId)
        if (!linksOn(machine)) return emptyList<Pair<String, String>>().also { reads[environmentId] = Read(now(), it) }
        val answer = machine.ask("peerLinks.names").value ?: return known(environmentId).first
        val links = answer.list("links").map { it.words("environmentId") to it.words("label") }.filter { it.first.isNotEmpty() }
        reads[environmentId] = Read(now(), links)
        return links
    }

    companion object {
        const val FRESH_MILLIS = 60_000L

        /** The paired machines, then the linked ones that are not paired here, named as this phone names them (T3 linkedEnvironmentNames). */
        fun all(paired: List<Pair<String, String>>, linked: List<Pair<String, String>>): List<Pair<String, String>> {
            val names = paired.toMap()
            return paired + linked.filter { it.first !in names }.map { (id, label) -> id to (names[id] ?: label) }
        }
    }
}
