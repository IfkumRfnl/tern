package dev.terncode.live

import dev.terncode.calls.long
import dev.terncode.calls.text
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** A file of a release: how long it is, and what it has to be. */
internal data class ReleaseFile(val size: Long, val sha256: String)

/**
 * A released version of the app, as `update.json` beside its APK says it (scripts/release.sh writes both). [profile]: which
 * code Android compiles as it installs, as app stores send it along; without it a new version runs slowly until the phone
 * has lain on its charger for a night.
 */
internal data class Release(val name: String, val code: Int, val size: Long, val sha256: String, val profile: ReleaseFile? = null) {
    val page: String get() = "$HOME/releases/tag/v$name"
    val dm: String get() = "$HOME/releases/download/v$name/tern-code-$name.dm"
    val apk: String get() = "$HOME/releases/download/v$name/tern-code-$name.apk"

    companion object {
        const val HOME = "https://github.com/IfkumRfnl/tern"

        /** Of the latest release, whichever that is. */
        const val LATEST = "$HOME/releases/latest/download/update.json"

        /** Null for anything but a whole and plain answer: its name becomes part of an address. */
        fun of(text: String): Release? {
            val o = try {
                Json.parseToJsonElement(text) as? JsonObject ?: return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            val code = o.long("code")?.takeIf { it in 1..Int.MAX_VALUE } ?: return null
            val size = o.long("size")?.takeIf { it in 1..MOST } ?: return null
            val name = o.text("version")?.takeIf(NAME::matches) ?: return null
            val profile = (o["profile"] as? JsonObject)?.let { p ->
                val long = p.long("size")?.takeIf { it in 1..MOST_PROFILE }
                val sha = p.text("sha256")?.takeIf(SHA::matches)
                if (long != null && sha != null) ReleaseFile(long, sha) else null
            }
            return Release(name, code.toInt(), size, o.text("sha256")?.takeIf(SHA::matches) ?: return null, profile)
        }

        private const val MOST = 100L shl 20
        private const val MOST_PROFILE = 4L shl 20
        private val NAME = Regex("\\d{1,4}(\\.\\d{1,4}){2}")
        private val SHA = Regex("[0-9a-f]{64}")
    }
}

/**
 * The newer version of the app in [folder]: what `update.json` said last, and the APK once it is here whole. [current]: the
 * version code that runs. What Android installs is checked again by Android: only an APK with the app's own key gets in.
 */
internal class Updates(private val folder: File, private val current: Int, private val web: WebFetch = WebFetch.Files) {
    private val said = File(folder, "update.json")

    /** When it was asked last; 0: never. */
    val asked: Long get() = said.lastModified()

    /** What is known without asking: only a version newer than this one. */
    fun known(): Release? = try {
        if (said.length() in 1..MOST_WORDS) Release.of(said.readText())?.takeIf { it.code > current } else null
    } catch (_: IOException) {
        null
    }

    /** Asks for the latest version. False: no answer that can be read. */
    fun ask(): Boolean {
        folder.mkdirs()
        val new = File(folder, "asked")
        try {
            if (!web.into(Release.LATEST, new, MOST_WORDS, any = true) || Release.of(new.readText()) == null || !new.renameTo(said)) return false
        } catch (_: IOException) {
            return false
        }
        val file = known()?.let(::file)
        // Of versions that are over, this one among them.
        folder.listFiles { f -> f.extension in KINDS && f.nameWithoutExtension != file?.nameWithoutExtension }?.forEach { it.delete() }
        return true
    }

    /** The APK of [release] if it is here whole. */
    fun ready(release: Release): File? = file(release).takeIf { it.length() == release.size && sha256(it) == release.sha256 }

    fun load(release: Release): File? {
        ready(release)?.let { return it }
        folder.mkdirs()
        val part = File(folder, "part")
        if (!web.into(release.apk, part, release.size, any = true) || !part.renameTo(file(release))) return null.also { part.delete() }
        val apk = ready(release) ?: return null.also { file(release).delete() }
        // It goes in without, if this does not come.
        release.profile?.let { p -> if (!web.into(release.dm, part, p.size, any = true) || !part.renameTo(profileOf(apk))) part.delete() }
        return apk
    }

    /** The profile beside [apk], if it came and is the one that was meant. */
    fun profile(apk: File): File? {
        val meant = known()?.profile ?: return null
        return profileOf(apk).takeIf { it.length() == meant.size && sha256(it) == meant.sha256 }
    }

    /** Android did not take the two together: the next try is without. */
    fun dropProfiles() {
        folder.listFiles { f -> f.extension == PROFILE }?.forEach { it.delete() }
    }

    private fun profileOf(apk: File) = File(folder, "${apk.nameWithoutExtension}.$PROFILE")

    private fun file(release: Release) = File(folder, "${release.code}.apk")

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { from ->
            val buffer = ByteArray(64 shl 10)
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val MOST_WORDS = 4096L
        const val PROFILE = "dm"
        val KINDS = setOf("apk", PROFILE)
    }
}
