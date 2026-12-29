package dev.terncode.cli.spike

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.MachineToken
import dev.terncode.connect.Secret
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** One exchange of a pairing code, from the moment before it was sent. A renewal adds a token to the same session. */
class Pairing(val number: Int, val slot: String, val base: HttpUrl, val machine: String, val startedAt: Long) {
    enum class State {
        /** Sent, and no answer was kept: T3 may or may not have made a session. */
        SENT,

        /** T3 said no by name, or nothing left this PC. */
        NOT_ISSUED,
        HELD,

        /** Seen refused by T3 after it was held. */
        REVOKED,
    }

    /** How far the proof is that this pairing renews after its token expired. */
    enum class Proof {
        NONE,

        /** The old token was seen expired and refused, and a new one was issued. Not used yet. */
        RENEWED,

        /** The new one was accepted and reached the inbox. Not measured again. */
        PROVEN,
    }

    var state = State.SENT
    var proof = Proof.NONE

    /** Oldest first. All of them: the session is over only when each is refused. */
    val tokens = ArrayList<Secret>()

    /** By the machine's clock, in seconds. */
    var issuedAt = 0L
    var lifetime = 0L

    val over get() = state == State.NOT_ISSUED || state == State.REVOKED

    /** Made by this spike and known here, but nothing proves that it ended. */
    val unknown get() = state == State.SENT

    fun json() = Secret(buildJsonObject {
        put("slot", slot); put("base", base.toString()); put("machine", machine); put("state", state.name)
        put("started", startedAt); put("issued", issuedAt); put("lifetime", lifetime); put("proof", proof.name)
        put("tokens", JsonArray(tokens.map { JsonPrimitive(it.reveal()) }))
    }.toString())

    fun at(): String = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(startedAt))

    companion object {
        fun read(number: Int, saved: Secret): Pairing {
            val json = Json.parseToJsonElement(saved.reveal()).jsonObject
            fun text(key: String) = json.getValue(key).jsonPrimitive.content
            return Pairing(number, text("slot"), text("base").toHttpUrl(), text("machine"), json.getValue("started").jsonPrimitive.long).apply {
                state = State.valueOf(text("state"))
                issuedAt = json.getValue("issued").jsonPrimitive.long
                lifetime = json.getValue("lifetime").jsonPrimitive.long
                proof = Proof.valueOf(json["proof"]?.jsonPrimitive?.content ?: Proof.NONE.name)
                json.getValue("tokens").jsonArray.forEach { tokens.add(Secret(it.jsonPrimitive.content)) }
            }
        }
    }
}

/** Every pairing this spike started, in the vault. None is ever dropped or overwritten by a later one. */
class PairingBook(private val session: SpikeSession) {
    fun all(): List<Pairing> = generateSequence(1) { it + 1 }.map { number -> session.stored("pairing.$number")?.let { Pairing.read(number, it) } }
        .takeWhile { it != null }.filterNotNull()
        .onEach { p -> (p.tokens.map(Secret::reveal) + p.machine).forEach(session::private) }.toList()

    fun current(slot: String): Pairing? = all().lastOrNull { it.slot == slot && it.state == Pairing.State.HELD }

    /** Written down before the code is sent. */
    fun begin(slot: String, base: HttpUrl, machine: String): Pairing {
        val pairing = Pairing(all().size + 1, slot, base, machine, session.world.now())
        save(pairing)
        session.aboutToIssue()
        return pairing
    }

    fun issued(pairing: Pairing, token: MachineToken, at: Long) {
        pairing.state = Pairing.State.HELD
        pairing.tokens.add(token.token)
        pairing.issuedAt = at
        pairing.lifetime = token.expiresInSeconds
        save(pairing)
        session.state.remember(due(pairing.slot), waitMinutes(token.expiresInSeconds))
    }

    /** Only a clear no means that nothing was made. */
    fun failed(pairing: Pairing, e: ConnectFailure) {
        if (e.refused || e.notSent) ended(pairing, Pairing.State.NOT_ISSUED)
    }

    fun proven(pairing: Pairing, proof: Pairing.Proof) {
        pairing.proof = proof
        save(pairing)
    }

    fun ended(pairing: Pairing, state: Pairing.State) {
        pairing.state = state
        save(pairing)
    }

    /** True only when every exchange this spike ever sent is known and was seen refused. */
    val allOver: Boolean get() = all().let { known -> known.all(Pairing::over) && known.size >= session.state.sent }

    private fun save(pairing: Pairing) = session.keep("pairing.${pairing.number}", pairing.json())

    companion object {
        const val RECHECK_MINUTES = 70L
        private const val LONGEST_WAIT = 180L

        fun due(slot: String) = "recheck $slot"

        /** Past the token's own end, within reason. */
        fun waitMinutes(lifetimeSeconds: Long) = maxOf(RECHECK_MINUTES, lifetimeSeconds / 60 + 10).coerceAtMost(LONGEST_WAIT)
    }
}
