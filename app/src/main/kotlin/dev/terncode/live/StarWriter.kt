package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.sync.SessionState
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Tells the machines what the user starred, as the official app does: in their settings, where every client of theirs sees it. Of the sync thread. */
internal class StarWriter(private val choices: Choices, private val later: (() -> Unit) -> Unit) : MachineWatcher {
    /** A machine is asked once per connection when it says no: an old one, or one that this phone may not set up. */
    private var isAsked = false
    private var mayAsk = true

    override fun status(machine: Machine) {
        if (machine.status.state != SessionState.Ready) {
            isAsked = false
            mayAsk = true
        } else tell(machine)
    }

    override fun catalog(machine: Machine) = tell(machine)

    fun tell(machine: Machine) {
        if (!machine.isOnline || isAsked || !mayAsk || machine.catalog.catalog.models.isEmpty()) return
        val open = choices.untold(machine.id)
        if (open.isEmpty()) return
        // A model that it does not offer is none of its business, and one that is so already needs no telling.
        val has = machine.catalog.favorites.toSet()
        val (news, rest) = open.entries.partition { (key, on) -> machine.catalog.catalog[key] != null && (key in has) != on }
        if (rest.isNotEmpty()) choices.told(machine.id, rest.associate { it.key to it.value })
        if (news.isEmpty()) return
        val what = news.associate { it.key to it.value }
        isAsked = true
        machine.wires.calls?.call("server.updateSettings", patch(what), MILLIS) { answer ->
            isAsked = false
            if (answer is Answer.Given) {
                machine.configured(buildJsonObject { put("type", "settingsUpdated"); putJsonObject("payload") { put("settings", answer.value) } }.toString())
                // After what it says now is in place: nothing flickers.
                later {
                    choices.told(machine.id, what)
                    machine.post { tell(machine) }
                }
            } else mayAsk = false
        }
    }

    private fun patch(what: Map<ModelKey, Boolean>): String = buildJsonObject {
        putJsonObject("patch") {
            putJsonArray("setModelFavorites") {
                for ((key, on) in what) add(buildJsonObject {
                    put("provider", key.instanceId)
                    put("model", key.model)
                    put("favorite", on)
                })
            }
        }
    }.toString()

    private companion object {
        const val MILLIS = 20_000L
    }
}
