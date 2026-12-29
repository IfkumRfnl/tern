// How machines are linked follows T3 Code packages/client-runtime/src/linkRequest.ts and linkBatch.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import java.net.URI
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** A machine that another one is to reach. [environmentId] is empty for one that is only an address. */
class LinkTarget(val environmentId: String, val label: String, val urls: List<String>)

/** What agents of one machine may do on another. */
enum class LinkAccess(val wire: String, internal val title: String, internal val about: String) {
    ReadOnly("read-only", "Read only", "Reads projects and threads, changes nothing"),
    Supervised("approval-required", "Supervised", "Asks before commands and file changes"),
    Edits("auto-accept-edits", "Edits", "File changes without asking"),
    Auto("auto", "Auto", "Asks only for what looks risky"),
    Full("full-access", "Full access", "Asks for nothing"),
}

/**
 * Asks the user which machine, with what access, and gets the one-use code. The code is made on the other machine with this
 * phone's own session there, and goes straight to the one that links: it is shown, kept and logged nowhere.
 */
class LinkFlow(private val machines: () -> List<MachineCalls>, private val urls: (String) -> List<String>, private val overlays: Overlays) {
    /** [existing]: another way out, by a machine that is linked already. */
    fun choose(from: MachineCalls, linked: Set<String>, hint: String = "", existing: ((String) -> Unit)? = null, done: (LinkTarget) -> Unit) {
        val words = hint.lowercase()
        val others = machines().filter { it.environmentId != from.environmentId }.sortedBy { if (words.isNotEmpty() && (it.name.lowercase() in words || words in it.name.lowercase())) 0 else 1 }
        val all = others.map { m ->
            val ways = urls(m.environmentId)
            val isLinked = m.environmentId in linked
            Choice(m as MachineCalls?, m.name, if (isLinked) "Linked already" else if (ways.isEmpty()) "No address that another machine can reach" else if (m.online.value) null else "This phone does not reach it now", Icons.Laptop)
        } + Choice<MachineCalls?>(null, "Another machine", "By its address and a pairing code", Icons.Link)
        overlays.choose("Link ${from.name} to", all) { m ->
            if (m == null) byAddress(done)
            else if (m.environmentId in linked) existing?.invoke(m.environmentId) ?: overlays.toast("${m.name} is linked already")
            else urls(m.environmentId).let { if (it.isEmpty()) overlays.toast("No address of ${m.name} is known that another machine can reach") else done(LinkTarget(m.environmentId, m.name, it)) }
        }
    }

    private fun byAddress(done: (LinkTarget) -> Unit) = overlays.ask("Another machine", "Address", "Next", about = "As the machine that links would reach it, with http:// or https://") { typed ->
        val origin = originOf(if ("://" in typed) typed else "https://$typed")
        if (origin == null) overlays.toast("That is no address") else done(LinkTarget("", origin, listOf(origin)))
    }

    /** [done] gets the access and the code. */
    fun access(target: LinkTarget, wanted: String?, done: suspend (LinkAccess, String) -> String?) {
        overlays.choose("What may agents do on ${target.label}?", LinkAccess.entries.map { Choice(it, it.title, it.about, selected = it.wire == (wanted ?: LinkAccess.Supervised.wire)) }) { access ->
            overlays.launch {
                val there = machines().firstOrNull { it.environmentId == target.environmentId }?.takeIf { it.online.value }
                val code = there?.let { mint(it, access) }
                if (code != null) finish(target, access, code, done)
                else overlays.ask("Pairing code", "Code from ${target.label}", "Link", about = "T3 there makes one in its settings, or with: t3 pair", hidden = true) { typed -> overlays.launch { finish(target, access, typed.trim(), done) } }
            }
        }
    }

    private suspend fun finish(target: LinkTarget, access: LinkAccess, code: String, done: suspend (LinkAccess, String) -> String?) {
        overlays.toast("Linking ${target.label}…")
        overlays.toast(done(access, code) ?: "Linked to ${target.label}")
    }

    private suspend fun mint(there: MachineCalls, access: LinkAccess): String? {
        if (!there.config.value.at("environment", "capabilities").flag("peerLinkPairingCodes")) return null
        val answer = there.http("api/auth/pairing-token", buildJsonObject {
            put("label", "T3 Code link")
            put("access", access.wire)
            put("purpose", "peer-link")
        })
        val v = answer.value
        return v.text("credential")?.takeIf { v.text("purpose") == "peer-link" && v.text("access") == access.wire }
    }
}

/** Scheme, host and port: what a pairing code is sent to. */
fun originOf(address: String): String? = runCatching {
    val u = URI(address.trim())
    if ((u.scheme == "http" || u.scheme == "https") && !u.host.isNullOrEmpty() && u.userInfo == null) "${u.scheme}://${u.host}${if (u.port > 0) ":${u.port}" else ""}" else null
}.getOrNull()

fun linksOn(calls: MachineCalls): Boolean = linksOn(calls.config.value)

private fun linksOn(config: JsonElement): Boolean =
    config.at("environment", "capabilities").flag("peerLinks") && config.at("settings").flag("linkedEnvironmentsEnabled")

/** Which machines agents of each machine can work on. */
@Composable
fun LinkedPage(theme: Theme, machines: List<MachineCalls>, urls: (String) -> List<String>, overlays: Overlays, onLabs: () -> Unit, onBack: () -> Unit) {
    val on = machines.filter { m ->
        key(m) { m.online.collectAsState().value && linksOn(m.config.collectAsState().value) }
    }
    var round by remember { mutableIntStateOf(0) }
    // A connection that comes back can have different links. Never offer to replace one from a stale list.
    val links = remember(on, round) { mutableStateMapOf<String, List<JsonElement>>() }
    val words = remember(on, round) { mutableStateMapOf<String, String>() }
    var busy by remember(on, round) { mutableStateOf(on.isNotEmpty()) }
    LaunchedEffect(on, round) {
        for (m in on) {
            val answer = m.ask("peerLinks.list")
            if (answer is Answer.Given) links[m.environmentId] = answer.value.list("links")
            words[m.environmentId] = answer.trouble(m.name).orEmpty()
        }
        busy = false
    }
    val currentMachines by rememberUpdatedState(machines)
    val flow = remember(urls, overlays) { LinkFlow({ currentMachines }, urls, overlays) }
    Page(theme, "Linked machines", onBack, busy = busy) {
        item("about") { PageWords(theme, "Agents on a machine can start, message and wait for threads on the machines it is linked to. The other machine can end a link at any time.") }
        if (on.isEmpty()) item("off") {
            Column {
                PageWords(theme, "None of the machines in reach has linking switched on.")
                Button(theme, "Open Labs", Modifier.padding(horizontal = 16.dp).fillMaxWidth()) { onLabs() }
            }
        }
        for (m in on) item(m.environmentId) {
            val mine = links[m.environmentId]
            val grants by m.grants.collectAsState()
            Column {
                SectionHeader(theme, "From ${m.name}", place = HeaderPlace.Group)
                words[m.environmentId]?.takeIf { it.isNotEmpty() }?.let { PageWords(theme, it, bad = true) }
                CardGroup(theme) {
                    Column {
                        mine?.forEachIndexed { i, link ->
                            ListRow(theme, link.words("label"), if (i > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.Laptop, health(link), onClick = { tapped(m, link, overlays) { round++ } })
                        }
                        if (grants.may("peerLinks.link")) ListRow(theme, "Link a machine", if (mine.isNullOrEmpty()) Modifier else Modifier.divider(theme, 48.dp), Icons.Plus, onClick = {
                            // Until it is known what is linked, a new link could take a working one's place.
                            val known = mine ?: return@ListRow overlays.toast("Its links are not known yet")
                            flow.choose(m, known.filter { it.text("status") != "expired" }.mapNotNullTo(HashSet()) { it.text("environmentId") }) { target ->
                                flow.access(target, null) { access, code -> link(m, target, access, code).also { round++ } }
                            }
                        })
                    }
                }
            }
        }
    }
}

private fun tapped(m: MachineCalls, link: JsonElement, overlays: Overlays, changed: () -> Unit) {
    // A pairing that may not hand out access cannot end a link either.
    if (!m.grants.value.may("peerLinks.unlink")) return
    val name = link.words("label")
    val about = listOf(LinkAccess.entries.firstOrNull { it.wire == link.text("access") }?.title.orEmpty(), link.list("urls").firstOrNull()?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
    overlays.choose(name, listOf(Choice(true, "Unlink", about, Icons.Trash))) {
        overlays.confirm("Unlink $name?", "Agents on ${m.name} can no longer work there.", "Unlink") {
            overlays.launch {
                val answer = m.ask("peerLinks.unlink", buildJsonObject { put("environmentId", link.words("environmentId")) })
                overlays.toast(answer.trouble(m.name) ?: if (answer.value.maybe("endedThere") == false) "Unlinked here. End it on $name too: it could not be told" else "Unlinked")
                changed()
            }
        }
    }
}

/** Null when [from] took it. */
suspend fun link(from: MachineCalls, target: LinkTarget, access: LinkAccess, code: String): String? = from.ask("peerLinks.link", buildJsonObject {
    put("url", target.urls.first())
    addresses("alternateUrls", target.urls.drop(1))
    put("pairingCode", code)
    put("access", access.wire)
    if (target.environmentId.isNotEmpty()) {
        put("expectedEnvironmentId", target.environmentId)
        put("expectedLabel", target.label)
    }
}, 60_000).trouble(from.name)

private fun JsonObjectBuilder.addresses(name: String, urls: List<String>) {
    if (urls.isNotEmpty()) putJsonArray(name) { for (u in urls) add(kotlinx.serialization.json.JsonPrimitive(u)) }
}

internal fun health(link: JsonElement, now: Instant = Instant.now()): String {
    val ends = link.text("expiresAt")?.let { runCatching { Instant.parse(it) }.getOrNull() }
    val days = ends?.let { Duration.between(now, it).toDays() }
    return when {
        link.text("status") == "expired" || ends != null && ends.isBefore(now) -> "Expired: link it again"
        link.text("status") == "unreachable" -> link.text("lastError") ?: "Does not answer now"
        link.text("lastError") != null -> link.words("lastError")
        days != null && days < 7 -> if (days < 1) "Expires today" else if (days == 1L) "Expires in 1 day" else "Expires in $days days"
        else -> "Reachable"
    }
}
