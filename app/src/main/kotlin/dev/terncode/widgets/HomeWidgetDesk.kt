// When the taps are told to the machine, and when they count as arrived, follows T3 Code
// apps/mobile-nitro/src/widgets/homeWidgets.ts and homeWidgetSync.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.widgets

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.live.Backend
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** How it stands with the widgets of a machine that is there. */
internal sealed interface WidgetsState {
    data object Loading : WidgetsState
    data object Here : WidgetsState

    /** An older T3 Code, which knows nothing of them. */
    data object Unknown : WidgetsState
    data class Failed(val words: String) : WidgetsState
}

/**
 * The widgets of all machines, followed while they are connected and never otherwise. One per process. [redraw]: what the
 * home screen shows is not right any more; any thread.
 */
internal class HomeWidgetDesk(private val store: HomeWidgetStore, private val scope: CoroutineScope, private val callsOf: (String) -> MachineCalls, private val notice: (String) -> Unit = {}, private val redraw: () -> Unit) {
    // Everything of here on one thread at a time.
    private val lane = Dispatchers.IO.limitedParallelism(1)
    private val said = MutableStateFlow<Map<String, WidgetsState>>(emptyMap())
    val states: StateFlow<Map<String, WidgetsState>> get() = said
    val widgets: StateFlow<List<HomeWidget>> get() = store.shown

    private val following = HashMap<String, Job>()

    /** Told to the machine: with [until], it is in every list from then on; without, there is no answer yet. */
    private class Sent(val rev: Long, val until: Instant?)

    private val sent = HashMap<String, Sent>()

    /** Told, and nobody knows whether they arrived. */
    private val unsure = HashSet<String>()

    /** Of a list that this connection brought. */
    private val live = HashSet<String>()

    /** After the backend has read its files. */
    fun follow(backend: Backend) {
        val before = backend.removed
        backend.removed = {
            before(it)
            forget(it)
        }
        backend.signedOut = ::forget
        backend.whenStarted {
            scope.launch(lane) {
                // Gone while nobody told: by a process that died over it.
                store.machines().filterNot(backend::holds).forEach(::forget)
                store.all()
                follow(backend.inbox.state.map { s -> s.environments.mapTo(LinkedHashSet<String>()) { it.id } })
            }
        }
    }

    internal suspend fun follow(machines: Flow<Set<String>>) = machines.distinctUntilChanged().collect { ids ->
        for (id in following.keys - ids) {
            following.remove(id)?.cancel()
            said.update { it - id }
        }
        for (id in ids) if (id !in following) following[id] = scope.launch(lane) { machine(callsOf(id)) }
    }

    /** At once, on the thread that asks: when it returns, nothing of the machine is kept. */
    fun forget(environmentId: String) {
        store.forget(environmentId)
        said.update { it - environmentId }
        redraw()
    }

    private suspend fun machine(calls: MachineCalls): Unit = calls.online.collectLatest { on ->
        val id = calls.environmentId
        live -= id
        if (!on) return@collectLatest
        do {
            var has = false
            calls.follow("homeWidgets.subscribe", again = false).collect { told ->
                when (told) {
                    Told.Began -> {
                        store.asked(id)
                        say(id, WidgetsState.Loading)
                    }
                    is Told.Value -> {
                        has = true
                        live += id
                        say(id, WidgetsState.Here)
                        if (store.put(id, HomeWidget.all(id, calls.name, told.value.list("widgets")))) redraw()
                        arrived(id)
                        tell(calls)
                    }
                    is Told.Refused -> say(id, WidgetsState.Failed(told.words))
                    // A machine that is there and does not know the question gives no answer to it.
                    Told.Lost, Told.Ended -> if (!has && calls.online.value) say(id, WidgetsState.Unknown)
                }
            }
            live -= id
            if (has) delay(AGAIN_MILLIS)
        } while (has)
    }

    private fun say(id: String, state: WidgetsState) = said.update { it + (id to state) }

    /** Something was tapped, or the app is in front again. Any thread. */
    fun tapped() {
        scope.launch(lane) { live.toList().forEach { id -> launch { tell(callsOf(id)) } } }
    }

    /** What the list has by now. */
    private fun arrived(environmentId: String) {
        for (w in store.of(environmentId)) {
            val until = sent[w.key]?.until ?: continue
            if (w.written?.isBefore(until) == true) continue
            store.arrived(w.key, checkNotNull(sent.remove(w.key)).rev)
            redraw()
        }
    }

    private fun tell(calls: MachineCalls) {
        for (w in store.of(calls.environmentId)) {
            val taps = store.taps(w.key)
            // One question at a time for each: what is tapped meanwhile goes after its answer.
            if (taps.isEmpty || w.key in sent) continue
            val open = taps.open(w, exceptShown = w.key !in unsure)
            if (open.isEmpty) {
                store.arrived(w.key, taps.rev)
                redraw()
                continue
            }
            sent[w.key] = Sent(taps.rev, null)
            scope.launch(lane) { tell(calls, w, open) }
        }
    }

    private suspend fun tell(calls: MachineCalls, w: HomeWidget, open: WidgetTaps) {
        val answer = calls.ask("homeWidgets.applyEdits", buildJsonObject {
            put("id", w.id)
            putJsonArray("items") {
                for (i in open.items) addJsonObject {
                    put("element", i.element)
                    put("item", i.item)
                    put("text", i.text)
                    put("done", i.done)
                }
            }
            putJsonArray("counters") {
                for (c in open.counters) addJsonObject {
                    put("element", c.element)
                    put("label", c.label)
                    put("value", c.value)
                }
            }
        })
        when (answer) {
            is Answer.Given -> {
                unsure -= w.key
                val until = answer.value.text("updatedAt")?.let { runCatching { Instant.parse(it) }.getOrNull() }
                if (until == null) {
                    sent -= w.key
                    store.arrived(w.key, open.rev)
                    redraw()
                } else {
                    sent[w.key] = Sent(open.rev, until)
                    arrived(calls.environmentId)
                }
                tell(calls)
            }
            is Answer.Refused -> {
                // The widget shows what is so, not what was wanted.
                sent -= w.key
                unsure -= w.key
                store.arrived(w.key, open.rev)
                redraw()
                notice("${w.title}: ${answer.words}")
            }
            // With the next list.
            Answer.None -> {
                sent -= w.key
                unsure += w.key
            }
        }
    }

    private companion object {
        const val AGAIN_MILLIS = 5_000L
    }
}
