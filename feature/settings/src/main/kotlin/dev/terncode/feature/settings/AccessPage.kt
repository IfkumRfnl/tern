package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Who may get to a machine, as the machine tells it from one moment to the next. Immutable. */
class Access(val links: List<JsonElement> = emptyList(), val sessions: List<JsonElement> = emptyList(), val devices: List<JsonElement> = emptyList()) {
    /** Devices of the T3 account that wait to be let in, the longest first. */
    val waiting: List<JsonElement> get() = links.filter { it.at("connectDeviceRequest") is JsonObject }.sortedBy { it.words("createdAt") }

    fun after(event: JsonElement): Access {
        val p = event["payload"] ?: return this
        return when (event.text("type")) {
            "snapshot" -> Access(p.list("pairingLinks"), p.list("clientSessions"), p.list("connectDevices"))
            "pairingLinkUpserted" -> Access(put(links, p, "id"), sessions, devices)
            "pairingLinkRemoved" -> Access(links.filter { it.text("id") != p.text("id") }, sessions, devices)
            "clientUpserted" -> Access(links, put(sessions, p, "sessionId"), devices)
            "clientRemoved" -> Access(links, sessions.filter { it.text("sessionId") != p.text("sessionId") }, devices)
            "connectDevicesUpdated", "connectDevicesChanged" -> Access(links, sessions, (p as? JsonArray) ?: p.list("connectDevices"))
            else -> this
        }
    }

    private fun put(all: List<JsonElement>, one: JsonElement, key: String) = if (all.any { it.text(key) == one.text(key) }) all.map { if (it.text(key) == one.text(key)) one else it } else all + one

    companion object {
        fun nameOf(client: JsonElement?): String = client.text("label") ?: listOfNotNull(client.text("browser"), client.text("os")).joinToString(" on ").ifEmpty { "A new device" }

        fun request(link: JsonElement): Pair<String, String> = link.at("connectDeviceRequest").let { nameOf(it.at("client")) to it.words("verificationCode") }
    }
}

/** What can be done about who gets in. Each is null when the machine took it. */
class AccessOrders(private val calls: MachineCalls) {
    suspend fun approve(link: String): String? = told(calls.http("api/auth/connect-devices/approve", buildJsonObject { put("pairingLinkId", link) }), "approved")
    suspend fun revokeLink(link: String): String? = told(calls.http("api/auth/pairing-links/revoke", buildJsonObject { put("id", link) }), "revoked")
    suspend fun revokeDevice(thumbprint: String): String? = told(calls.http("api/auth/connect-devices/revoke", buildJsonObject { put("proofKeyThumbprint", thumbprint) }), "revoked")
    suspend fun revokeClient(session: String): String? = told(calls.http("api/auth/clients/revoke", buildJsonObject { put("sessionId", session) }), "revoked")
    suspend fun revokeOthers(): Pair<Int, String?> = calls.http("api/auth/clients/revoke-others", JsonObject(emptyMap())).let { (it.value.long("revokedCount") ?: 0).toInt() to it.trouble(calls.name) }
    suspend fun pairingCode(label: String): Answer = calls.http("api/auth/pairing-token", buildJsonObject { put("label", label) })

    private fun told(answer: Answer, done: String): String? = answer.trouble(calls.name) ?: if (answer.value.maybe(done) == false) "It is not there any more" else null
}

@Stable
private class AccessModel {
    var now by mutableStateOf<Access?>(null)
    var words by mutableStateOf("")
}

/** Who is signed in to a machine, who waits, and codes for others. */
@Composable
fun AccessPage(theme: Theme, calls: MachineCalls, urls: List<String>, overlays: Overlays, onShare: (String) -> Unit, onBack: () -> Unit) {
    val model = remember(calls) { AccessModel() }
    val orders = remember(calls) { AccessOrders(calls) }
    LaunchedEffect(calls) {
        calls.follow("subscribeAuthAccess").collect { told ->
            when (told) {
                is Told.Value -> {
                    model.now = (model.now ?: Access()).after(told.value)
                    model.words = ""
                }
                is Told.Refused -> model.words = told.words
                else -> Unit
            }
        }
    }
    fun act(done: String, job: suspend () -> String?) = overlays.launch { overlays.toast(job() ?: done) }
    val now = model.now
    Page(theme, "Access to ${calls.name}", onBack, busy = now == null && model.words.isEmpty()) {
        if (model.words.isNotEmpty()) item("words") { PageWords(theme, model.words, bad = true) }
        if (now == null) return@Page
        if (now.waiting.isNotEmpty()) item("waiting") {
            Column {
                SectionHeader(theme, "Waits to be let in", place = HeaderPlace.Group)
                CardGroup(theme) {
                    Column {
                        now.waiting.forEachIndexed { i, link ->
                            val (name, code) = Access.request(link)
                            Column {
                                SettingRow(theme, name, "Shows the code $code", i > 0) { }
                                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                                    Button(theme, "Deny", Modifier.weight(1f)) { act("Denied") { orders.revokeLink(link.words("id")) } }
                                    Button(theme, "Approve", Modifier.weight(1f), ButtonKind.Primary) { act("Approved") { orders.approve(link.words("id")) } }
                                }
                            }
                        }
                    }
                }
            }
        }
        item("sessions") {
            Column {
                SectionHeader(theme, "Signed in", place = HeaderPlace.Group)
                CardGroup(theme) {
                    Column {
                        now.sessions.sortedByDescending { it.flag("current") }.forEachIndexed { i, s ->
                            val mine = s.flag("current")
                            val about = listOf(if (mine) "This phone" else if (s.flag("connected")) "Connected" else "Last here ${day(s.text("lastConnectedAt") ?: s.words("issuedAt"))}", s.at("client").words("os"), s.at("client").words("ipAddress")).filter { it.isNotEmpty() }.joinToString(" · ")
                            SettingRow(theme, Access.nameOf(s["client"]).let { if (it == "A new device") "A device" else it }, about, i > 0) {
                                if (!mine) IconButton(theme, Icons.Logout, "Sign it out") { overlays.confirm("Sign it out?", "It needs a new pairing code to come back.", "Sign out") { act("Signed out") { orders.revokeClient(s.words("sessionId")) } } }
                            }
                        }
                    }
                }
                if (now.sessions.count { !it.flag("current") } > 0) Button(theme, "Sign out all others", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    overlays.confirm("Sign out all others?", "Every other app and browser loses ${calls.name}, the desktop app too.", "Sign out") {
                        overlays.launch { orders.revokeOthers().let { (n, no) -> overlays.toast(no ?: "Signed out: $n") } }
                    }
                }
            }
        }
        if (now.devices.isNotEmpty()) item("devices") {
            Column {
                SectionHeader(theme, "Let in by T3 Connect", place = HeaderPlace.Group)
                CardGroup(theme) {
                    Column {
                        now.devices.forEachIndexed { i, d ->
                            SettingRow(theme, Access.nameOf(d["client"]), "Since ${day(d.words("approvedAt"))} · ${d.words("verificationCode")}", i > 0) {
                                IconButton(theme, Icons.Trash, "Remove") { overlays.confirm("Remove this device?", "It is asked for again when it comes back.", "Remove") { act("Removed") { orders.revokeDevice(d.words("proofKeyThumbprint")) } } }
                            }
                        }
                    }
                }
            }
        }
        val codes = now.links.filter { it.at("connectDeviceRequest") !is JsonObject }
        item("codes") {
            Column {
                SectionHeader(theme, "Pairing codes", place = HeaderPlace.Group)
                CardGroup(theme) {
                    Column {
                        codes.forEachIndexed { i, link ->
                            SettingRow(theme, link.text("label") ?: "Pairing code", "Not used yet. Ends ${day(link.words("expiresAt"))}", i > 0) {
                                IconButton(theme, Icons.Trash, "Take it back") { act("Taken back") { orders.revokeLink(link.words("id")) } }
                            }
                        }
                        SettingRow(theme, "New code", "For one more app or browser, once", codes.isNotEmpty()) {
                            Button(theme, "Make", small = true) {
                                overlays.confirm("Make a pairing code?", "Whoever has it can do on ${calls.name} what you can.", "Make", danger = false) {
                                    overlays.launch {
                                        val answer = orders.pairingCode("Tern Code")
                                        val code = answer.value.text("credential") ?: return@launch overlays.toast(answer.trouble(calls.name) ?: "No code came")
                                        val links = urls.map { "$it/pair#token=$code" }
                                        overlays.choose("Pairing code", listOf(Choice(code, "Share the code", "It counts once", Icons.Key)) + links.map { Choice(it, "Share as a link", it.substringBefore("/pair#"), Icons.Link) }) { onShare(it) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun day(iso: String): String = runCatching { java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.MEDIUM, java.time.format.FormatStyle.SHORT).format(java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault())) }.getOrDefault("")
