// What is kept, and for how long, follows T3 Code apps/mobile-nitro/src/widgets/homeWidgets.ts (mergeHomeWidgetCache) and
// HomeWidgetEditReceiver.kt at bd8b92385 (MIT, see NOTICE).
package dev.terncode.widgets

import android.content.Context
import dev.terncode.calls.flag
import dev.terncode.calls.int
import dev.terncode.calls.items
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.live.WholeFile
import dev.terncode.live.text
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The machines' widgets as they were last said, the taps on them that have not arrived, and which widget each place on the
 * home screen shows. In files that no backup takes, so that the home screen is drawn without the app. Not on the main thread.
 */
internal class HomeWidgetStore(folder: File) {
    private val widgetFile = WholeFile(File(folder, "home-widgets"))
    private val tapFile = WholeFile(File(folder, "home-widget-taps"))
    private val placeFile = WholeFile(File(folder, "home-widget-places"))
    private val widgets: LinkedHashMap<String, List<HomeWidget>> by lazy {
        LinkedHashMap<String, List<HomeWidget>>().also { all ->
            for (m in read(widgetFile)) m.text("id")?.let { id -> all[id] = HomeWidget.all(id, m.words("name"), m.list("widgets")) }
        }
    }
    private val taps: HashMap<String, WidgetTaps> by lazy {
        HashMap<String, WidgetTaps>().also { all ->
            for (t in read(tapFile)) t.text("key")?.let { key ->
                all[key] = WidgetTaps(
                    t.long("rev") ?: 0,
                    t.list("items").map { WidgetTaps.Item(it.int("element"), it.int("item"), it.words("text"), it.flag("done")) },
                    t.list("counters").map { WidgetTaps.Count(it.int("element"), it.words("label"), it.long("value") ?: 0) },
                )
            }
        }
    }
    private val places: HashMap<Int, String> by lazy { HashMap<Int, String>().also { all -> for (p in read(placeFile)) p.text("key")?.let { all[p.int("place")] = it } } }
    private val flow = MutableStateFlow<List<HomeWidget>>(emptyList())

    /** The latest first. Empty until [all] was asked for once. */
    val shown: StateFlow<List<HomeWidget>> get() = flow

    @Synchronized
    fun all(): List<HomeWidget> = widgets.values.flatten().sortedByDescending { it.updatedAt }.also { flow.value = it }

    @Synchronized
    fun of(environmentId: String): List<HomeWidget> = widgets[environmentId].orEmpty()

    @Synchronized
    fun machines(): Set<String> = widgets.keys + taps.keys.map(::machineOf)

    /** Machines that went: what a stream still brings of them is not taken. */
    private val forgotten = HashSet<String>()

    /** The machine is asked anew, so it is the phone's again. */
    @Synchronized
    fun asked(environmentId: String) {
        forgotten -= environmentId
    }

    /** False when they were so already. */
    @Synchronized
    fun put(environmentId: String, all: List<HomeWidget>): Boolean {
        if (environmentId in forgotten) return false
        val before = widgets[environmentId]
        if (before != null && before.size == all.size && before.indices.all { before[it].raw == all[it].raw && before[it].machine == all[it].machine }) return false
        widgets[environmentId] = all
        write()
        val there = all.mapTo(HashSet()) { it.key }
        if (taps.keys.removeAll { machineOf(it) == environmentId && it !in there }) writeTaps()
        all()
        return true
    }

    /** The machine is not the phone's any more: nothing of its widgets stays. */
    @Synchronized
    fun forget(environmentId: String) {
        forgotten += environmentId
        // Also when none was read: what cannot be read is not to stay either.
        widgets.remove(environmentId)
        if (!write()) widgetFile.delete()
        taps.keys.removeAll { machineOf(it) == environmentId }
        if (!writeTaps()) tapFile.delete()
        all()
    }

    private fun write(): Boolean = write(widgetFile, buildJsonArray {
        for ((id, all) in widgets) addJsonObject {
            put("id", id)
            put("name", all.firstOrNull()?.machine.orEmpty())
            putJsonArray("widgets") { all.forEach { add(it.raw) } }
        }
    })

    // Taps

    @Synchronized
    fun taps(key: String): WidgetTaps = taps[key] ?: WidgetTaps.NONE

    /** Nothing is kept of a tap on a widget that is not there any more. */
    @Synchronized
    fun tap(key: String, change: (WidgetTaps) -> WidgetTaps) {
        if (widgets.values.none { all -> all.any { it.key == key } }) return
        taps[key] = change(taps(key))
        writeTaps()
    }

    /** They have arrived, unless one was made since [rev]. */
    @Synchronized
    fun arrived(key: String, rev: Long) {
        if (taps[key]?.rev != rev) return
        taps.remove(key)
        writeTaps()
    }

    private fun writeTaps(): Boolean = write(tapFile, buildJsonArray {
        for ((key, t) in taps) addJsonObject {
            put("key", key)
            put("rev", t.rev)
            putJsonArray("items") {
                for (i in t.items) addJsonObject {
                    put("element", i.element)
                    put("item", i.item)
                    put("text", i.text)
                    put("done", i.done)
                }
            }
            putJsonArray("counters") {
                for (c in t.counters) addJsonObject {
                    put("element", c.element)
                    put("label", c.label)
                    put("value", c.value)
                }
            }
        }
    })

    // Places

    /** Null: nobody chose, and the latest is shown. */
    @Synchronized
    fun chosen(place: Int): String? = places[place]

    @Synchronized
    fun choose(place: Int, key: String) {
        places[place] = key
        writePlaces()
    }

    @Synchronized
    fun left(gone: IntArray) {
        if (places.keys.removeAll { it in gone }) writePlaces()
    }

    private fun writePlaces() = write(placeFile, buildJsonArray {
        for ((place, key) in places) addJsonObject {
            put("place", place)
            put("key", key)
        }
    })

    private fun read(file: WholeFile): List<JsonElement> = file.read { Json.parseToJsonElement(it.text()) }.items

    private fun write(file: WholeFile, all: JsonArray): Boolean = file.write { it.text(all.toString()) }

    companion object {
        /** Widget ids have no slash. */
        private fun machineOf(key: String) = key.substringBeforeLast('/')

        @Volatile
        private var made: HomeWidgetStore? = null

        /** One per process: the app and the home screen's receivers read and write the same. */
        fun of(context: Context): HomeWidgetStore = made ?: synchronized(this) { made ?: HomeWidgetStore(context.applicationContext.noBackupFilesDir).also { made = it } }
    }
}
