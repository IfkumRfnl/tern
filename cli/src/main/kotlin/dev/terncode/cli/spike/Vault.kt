package dev.terncode.cli.spike

import dev.terncode.connect.Secret
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Protects the vault's key for this Windows user. Null means: not available here. */
interface KeyProtector {
    val name: String
    fun protect(key: ByteArray): ByteArray?
    fun unprotect(data: ByteArray): ByteArray?
}

/**
 * Windows DPAPI through Windows PowerShell, which is part of Windows: no dependency. The key travels over the
 * child's standard input and output only, so it is in no command line, environment, log or script.
 */
open class DpapiProcess(private val command: (method: String) -> List<String>, private val timeoutMs: Long) : KeyProtector {
    override val name = "dpapi"
    override fun protect(key: ByteArray) = run("Protect", key)
    override fun unprotect(data: ByteArray) = run("Unprotect", data)

    /** Null after [timeoutMs] at the latest, whatever the child does with its pipes. */
    private fun run(method: String, input: ByteArray): ByteArray? = runCatching {
        val builder = ProcessBuilder(command(method)).redirectError(ProcessBuilder.Redirect.DISCARD)
        builder.environment().keys.removeIf { it.startsWith("T3CODE_") || it.startsWith("CLAUDE") }
        val process = builder.start()
        try {
            val out = CompletableFuture.supplyAsync({
                process.outputStream.use { it.write((Base64.getEncoder().encodeToString(input) + "\n").toByteArray()) }
                process.inputStream.readBytes().decodeToString().trim()
            }, { Thread.ofVirtual().start(it) }).get(timeoutMs, TimeUnit.MILLISECONDS)
            if (process.waitFor(1, TimeUnit.SECONDS) && process.exitValue() == 0 && out.isNotEmpty()) Base64.getDecoder().decode(out) else null
        } finally {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
        }
    }.getOrNull()
}

object Dpapi : DpapiProcess({ method ->
    val script = "Add-Type -AssemblyName System.Security; \$d=[Convert]::FromBase64String([Console]::In.ReadLine()); " +
        "[Console]::Out.Write([Convert]::ToBase64String([Security.Cryptography.ProtectedData]::$method(\$d,\$null,'CurrentUser')))"
    listOf("${System.getenv("SystemRoot")}\\System32\\WindowsPowerShell\\v1.0\\powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script)
}, timeoutMs = 20_000)

/**
 * The spike's secrets: one AES-GCM file, its key protected by DPAPI, both readable by this user only, under
 * `%LOCALAPPDATA%\TernCode\spike`. Whatever goes wrong while reading is [VaultUnreadable]; nothing is replaced then.
 */
class Vault(
    private val dir: Path,
    private val name: String,
    private val protector: KeyProtector,
    /** Asked when DPAPI does not answer: may the key be kept under file permissions alone? Throws to stop. */
    private val onUnprotected: () -> Unit,
) {
    private val keyFile = dir.resolve("$name.key")
    private val dataFile = dir.resolve("$name.bin")
    private val temp = dir.resolve("$name.tmp")
    private var entries: MutableMap<String, String>? = null
    private var key: ByteArray? = null

    /** `dpapi`, or `user_acl` when DPAPI could not be reached and the key file is only protected by its permissions. */
    var protection = "none"; private set

    val exists get() = !Files.notExists(dataFile)

    operator fun get(entry: String): Secret? = load()[entry]?.let(::Secret)

    operator fun set(entry: String, value: Secret) {
        load()[entry] = value.reveal()
        save()
    }

    fun remove(entry: String) {
        if (load().remove(entry) != null) save()
    }

    /** The next access reads the files again. */
    fun reload() {
        entries = null
        key?.fill(0)
        key = null
    }

    private fun load(): MutableMap<String, String> = entries ?: read().also { entries = it }

    private fun read(): MutableMap<String, String> {
        // Anew only when the file is known not to be there.
        if (!exists) return LinkedHashMap()
        return try {
            val bytes = Files.readAllBytes(dataFile)
            val plain = cipher(Cipher.DECRYPT_MODE, bytes.copyOfRange(0, 12), readKey()).doFinal(bytes, 12, bytes.size - 12)
            Json.parseToJsonElement(plain.decodeToString()).jsonObject.mapValuesTo(LinkedHashMap()) { it.value.jsonPrimitive.content }
        } catch (e: Exception) {
            throw if (e is VaultUnreadable) e else VaultUnreadable()
        }
    }

    private fun save() {
        val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
        val plain = JsonObject(load().mapValues { JsonPrimitive(it.value) }).toString().toByteArray()
        // A key without data protects nothing; with data it was read by load().
        val saved = cipher(Cipher.ENCRYPT_MODE, nonce, key ?: newKey())
        SpikeFiles.replace(dataFile, temp, nonce + saved.doFinal(plain), private = true)
    }

    private fun cipher(mode: Int, nonce: ByteArray, with: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(with, "AES"), GCMParameterSpec(128, nonce))
        updateAAD(name.toByteArray())
    }

    private fun readKey(): ByteArray {
        val bytes = Files.readAllBytes(keyFile)
        val body = bytes.copyOfRange(1, bytes.size)
        protection = if (bytes[0] == DPAPI) protector.name else "user_acl"
        val opened = if (bytes[0] == DPAPI) protector.unprotect(body) else body.takeIf { bytes[0] == PLAIN }
        return opened?.takeIf { it.size == KEY_BYTES }?.also { key = it } ?: throw VaultUnreadable()
    }

    private fun newKey(): ByteArray {
        val fresh = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        val wrapped = protector.protect(fresh)
        if (wrapped == null) onUnprotected()
        SpikeFiles.replace(keyFile, temp, if (wrapped != null) byteArrayOf(DPAPI) + wrapped else byteArrayOf(PLAIN) + fresh, private = true)
        protection = if (wrapped != null) protector.name else "user_acl"
        key = fresh
        return fresh
    }

    private companion object {
        const val DPAPI: Byte = 1
        const val PLAIN: Byte = 0
        const val KEY_BYTES = 32
    }
}

class VaultUnreadable : RuntimeException("the stored spike secrets cannot be read", null, false, false)
