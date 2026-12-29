package dev.terncode.feature.devices

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.words
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** [only]: the host speaks the one stream format for both platforms. */
@Immutable
data class Device(val host: String, val hostName: String, val id: String, val ios: Boolean, val name: String, val version: String, val booted: Boolean, val physical: Boolean, val only: Boolean) {
    val key: String get() = "$host/$id"
}

@Immutable
data class DeviceHost(val id: String, val name: String, val status: String, val detail: String, val why: List<String>)

@Immutable
data class DevicesState(val isOn: Boolean = false, val hosts: List<DeviceHost> = emptyList(), val devices: List<Device> = emptyList(), /** Of threads: thread and device key. */ val open: List<Pair<String, String>> = emptyList(), val booting: Set<String> = emptySet(), val retries: Boolean = false) {
    companion object {
        fun of(v: JsonElement): DevicesState {
            val hosts = v.list("hosts") + v.list("easHosts") + v.list("simlockHosts")
            val names = hosts.associate { it.words("id") to it.words("label") }
            val only = hosts.filter { it.text("kind") == "simlock" }.mapTo(HashSet()) { it.words("id") }
            fun device(d: JsonElement) = Device(d.words("hostId"), names[d.words("hostId")].orEmpty(), d.words("id"), d.text("platform") == "ios", d.words("name"), d.words("version"), d.flag("booted"), d.flag("physical"), d.words("hostId") in only)
            val statuses = v["hostStatuses"] as? JsonObject
            return DevicesState(
                v.text("hostStatus") != "disabled",
                hosts.map { h -> DeviceHost(h.words("id"), h.words("label"), statuses?.get(h.words("id")).words("status"), statuses?.get(h.words("id")).words("detail"), h.list("platforms").filter { !it.flag("available") }.mapNotNull { it.text("reason") }) },
                v.list("devices").map(::device),
                v.list("sessions").map { it.words("threadId") to "${it.words("hostId")}/${it.words("deviceId")}" },
                v.list("bootingDevices").mapTo(HashSet()) { "${it.words("hostId")}/${it.words("id")}" },
                v.flag("supportsHostRetry"),
            )
        }
    }
}

/** The devices a machine has. Main thread. */
@Stable
class DevicesModel(val calls: MachineCalls, val threadId: String, private val tell: (String) -> Unit) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var state by mutableStateOf<DevicesState?>(null)
        private set
    var trouble by mutableStateOf("")
        private set
    var busy by mutableStateOf("")
        private set

    init {
        scope.launch {
            calls.follow("subscribeDeviceState").collect { told ->
                when (told) {
                    is Told.Value -> {
                        state = DevicesState.of(told.value)
                        trouble = ""
                    }
                    is Told.Refused -> trouble = told.words
                    else -> Unit
                }
            }
        }
        // Looks for them, as the panel of T3 does when it is opened.
        ask("look", "device.list", JsonObject(emptyMap())) { }
    }

    private fun ask(name: String, method: String, body: JsonObject, done: (Answer.Given) -> Unit) {
        scope.launch {
            busy = name
            val answer = calls.ask(method, body, 180_000)
            busy = ""
            if (answer is Answer.Given) done(answer) else answer.trouble(calls.name)?.let { if (name == "look") trouble = it else tell(it) }
        }
    }

    fun enable() = ask("enable", "device.configure", buildJsonObject { put("enabled", true) }) { ask("look", "device.list", JsonObject(emptyMap())) { } }

    fun retry(host: String) = ask("retry", "device.list", buildJsonObject { put("retryHostId", host) }) { }

    fun open(d: Device, done: () -> Unit) = ask(d.key, "device.open", JsonObject(of(d) + buildJsonObject { put("threadId", threadId) })) { done() }

    fun close(d: Device) = ask(d.key, "device.close", buildJsonObject {
        put("threadId", threadId)
        put("hostId", d.host)
        put("deviceId", d.id)
    }) { }

    fun shutDown(d: Device) = ask(d.key, "device.shutdown", of(d)) { }

    override fun close() = scope.cancel()

    companion object {
        private fun of(d: Device) = buildJsonObject {
            put("hostId", d.host)
            put("deviceId", d.id)
            put("platform", if (d.ios) "ios" else "android")
        }

        /** Null when it was done. */
        suspend fun shutDown(calls: MachineCalls, d: Device): String? = calls.ask("device.shutdown", of(d), 180_000).trouble(calls.name)
    }
}
