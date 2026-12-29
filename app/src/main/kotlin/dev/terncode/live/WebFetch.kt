package dev.terncode.live

import dev.terncode.design.picture.SvgSize
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

/**
 * The one way a picture comes from the web: only to a named host on the usual port that is out on the internet (never
 * this phone or the network it is on, checked again at each redirect), no cookies, no name and password, only a picture
 * (SVG only where asked, for pictures written in markdown, and at most [SvgSize.MOST_TEXT]; a PDF only where asked, for one
 * linked in a message, as T3 opens it in its PDF view) and no more than so many bytes. [get]: one request; [isPublic]: every
 * address of a host is out on the internet.
 */
internal class WebFetch(
    private val get: (URL) -> Fetched? = { fetchOnce(it) },
    private val isPublic: (String) -> Boolean = { resolvesPublic(it) },
    private val part: (URL, Long) -> Fetched? = { url, from -> fetchOnce(url, VIDEOS, "bytes=$from-") },
) {
    /** What came: a picture's bytes, or where it is instead. */
    class Fetched(
        val type: String, val body: InputStream?, val moved: String? = null,
        /** Of the whole file; -1 where the server does not say. */
        val total: Long = -1,
        /** Where in the file [body] begins: a server may send all of it when a part was asked for. */
        val from: Long = 0,
        private val cut: () -> Unit = {},
    ) {
        /** Ends the connection, also while it is read. */
        fun end() = runCatching(cut).let { }
    }

    /** The video at [url] from byte [from] on, as it comes. Null: refused, no video, or it does not come. */
    fun video(url: String, from: Long): Fetched? {
        var at = url
        try {
            repeat(MOST_MOVES + 1) {
                if (!isAllowed(at, plain = true) || !isPublic(URI(at).host)) return null
                val got = part(URL(at), from) ?: return null
                val moved = got.moved ?: return got.takeIf { it.body != null && isVideo(it.type.lowercase()) } ?: null.also { got.end() }
                at = URI(at).resolve(moved).toString()
            }
        } catch (_: IOException) {
        } catch (_: IllegalArgumentException) {
        }
        return null
    }

    /**
     * Writes the picture at [url] into [file], at most [most] bytes; [plain]: `http:` too, as T3 loads markdown pictures;
     * [svg]: SVG too, as T3 draws one in a message; [video]: a video instead of a picture, as T3 plays one written in a
     * message; [pdf]: a PDF instead of a picture, as T3 opens one linked in a message; [any]: whatever it is, for the app's own releases. False when it did not come.
     */
    fun into(url: String, file: File, most: Long, plain: Boolean = false, svg: Boolean = false, video: Boolean = false, pdf: Boolean = false, any: Boolean = false): Boolean {
        var at = url
        try {
            repeat(MOST_MOVES + 1) {
                if (!isAllowed(at, plain) || !isPublic(URI(at).host)) return false
                val got = get(URL(at)) ?: return false
                val moved = got.moved
                if (moved != null) {
                    at = URI(at).resolve(moved).toString()
                    return@repeat
                }
                val body = got.body ?: return false
                val type = got.type.lowercase()
                val isSvg = type.startsWith("image/svg")
                val isKind = when {
                    any -> true
                    pdf -> type.startsWith(PDF)
                    video -> isVideo(type)
                    else -> type.startsWith("image/") && (!isSvg || svg)
                }
                if (!isKind || got.total > most) {
                    // Closing alone might read the rest of it first.
                    got.end()
                    return false.also { body.close() }
                }
                return body.use { copyAtMost(it, file, if (isSvg) minOf(most, SvgSize.MOST_TEXT.toLong()) else most) }
            }
            return false
        } catch (_: IOException) {
            return false
        } catch (_: IllegalArgumentException) {
            return false
        }
    }

    /** What the server says [url] is, in small letters; its bytes are not read. Null when it did not say. */
    fun type(url: String): String? {
        var at = url
        try {
            repeat(MOST_MOVES + 1) {
                if (!isAllowed(at, plain = true) || !isPublic(URI(at).host)) return null
                val got = get(URL(at)) ?: return null
                val moved = got.moved ?: return got.type.lowercase().also { got.body?.close() }
                at = URI(at).resolve(moved).toString()
            }
        } catch (_: IOException) {
        } catch (_: IllegalArgumentException) {
        }
        return null
    }

    private fun copyAtMost(from: InputStream, to: File, most: Long): Boolean = to.outputStream().use { out ->
        var total = 0L
        val buffer = ByteArray(16 shl 10)
        while (true) {
            val n = from.read(buffer)
            if (n < 0) break
            total += n
            if (total > most) return@use false
            out.write(buffer, 0, n)
        }
        true
    }

    companion object {
        private const val MOST_MOVES = 3

        /** What a server says of a file it does not name, a video among them. */
        private const val OCTETS = "application/octet-stream"

        private const val PDF = "application/pdf"
        private const val PICTURES = "image/png,image/jpeg,image/gif,image/webp,image/avif,image/*;q=0.8"

        private const val VIDEOS = "video/*,*/*;q=0.8"

        private fun isVideo(type: String) = type.startsWith("video/") || type.startsWith(OCTETS)

        /** `bytes 100-199/1234`: where it begins, and of how many; -1 for what is not said. */
        internal fun rangeOf(said: String?): Pair<Long, Long> {
            val m = said?.let(RANGE::matchEntire) ?: return -1L to -1L
            return (m.groupValues[1].toLongOrNull() ?: -1L) to (m.groupValues[2].toLongOrNull() ?: -1L)
        }

        private val RANGE = Regex("bytes (\\d+)-\\d*/(\\d+|\\*)")

        /** The real one. */
        val Web = WebFetch()

        /** The real one for PDFs linked in messages: it asks for a PDF. */
        val Pdfs = WebFetch(get = { fetchOnce(it, PDF) })

        /** The real one for the app's own releases: it asks for any file. */
        val Files = WebFetch(get = { fetchOnce(it, "*/*") })

        /** The real one for [type]: it asks for one byte. */
        val Types = WebFetch(get = { fetchOnce(it, "*/*", "bytes=0-0") })

        /** How large a PDF on the web may be. */
        const val MOST_PDF = 50L shl 20

        /** How large a picture written in markdown may be: a screenshot. */
        const val MOST_MARKDOWN = 8L shl 20

        /**
         * https (or, with [plain], http), the usual port, a name and not an address, nobody's name and password in it.
         * Where the name leads is checked when it is fetched.
         */
        fun isAllowed(url: String, plain: Boolean = false): Boolean {
            val uri = try {
                URI(url)
            } catch (_: Exception) {
                return false
            }
            val host = uri.host ?: return false
            val scheme = uri.scheme.orEmpty().lowercase()
            val port = when (scheme) {
                "https" -> 443
                "http" -> if (plain) 80 else return false
                else -> return false
            }
            if (uri.rawUserInfo != null || (uri.port != -1 && uri.port != port)) return false
            if (host.equals("localhost", ignoreCase = true) || host.endsWith(".localhost", ignoreCase = true) || host.endsWith(".local", ignoreCase = true)) return false
            // An address, not a name: v4 numbers, or v6 in brackets.
            if (host.startsWith("[") || host.all { it.isDigit() || it == '.' } || '.' !in host) return false
            return true
        }

        /** Every address of [host] is out on the internet: not this phone, not the network it is on. */
        fun resolvesPublic(host: String): Boolean = try {
            InetAddress.getAllByName(host).none { it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress || it.isMulticastAddress || isUniqueLocal(it) || isShared(it) }
        } catch (_: IOException) {
            false
        }

        private fun isUniqueLocal(address: InetAddress): Boolean = address.address.size == 16 && (address.address[0].toInt() and 0xFE) == 0xFC

        /** 100.64.0.0/10, behind a carrier's or a tunnel's address translation (Tailscale's are there). */
        private fun isShared(address: InetAddress): Boolean = address.address.size == 4 && address.address[0].toInt() == 100 && (address.address[1].toInt() and 0xC0) == 0x40

        fun fetchOnce(url: URL, accept: String = PICTURES, range: String? = null): Fetched? {
            val connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", accept)
            range?.let { connection.setRequestProperty("Range", it) }
            connection.setRequestProperty("User-Agent", "TernCode")
            val code = connection.responseCode
            return when (code) {
                206 -> {
                    val (from, total) = rangeOf(connection.getHeaderField("Content-Range"))
                    if (from < 0) null.also { connection.disconnect() }
                    else Fetched(connection.contentType.orEmpty(), connection.inputStream, total = total, from = from, cut = connection::disconnect)
                }
                in 200..299 -> Fetched(connection.contentType.orEmpty(), connection.inputStream, total = connection.contentLengthLong, cut = connection::disconnect)
                301, 302, 303, 307, 308 -> connection.getHeaderField("Location")?.let { Fetched("", null, it) }.also { connection.disconnect() }
                else -> null.also { connection.disconnect() }
            }
        }
    }
}
