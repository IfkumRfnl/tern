package dev.terncode.cli

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

const val PROTOCOL = "2"
const val PROTOCOL_HEADER = "x-t3-orchestration-protocol"
const val USER_AGENT = "TernCode/0.0.1 (JVM; unofficial third-party client)"

class HttpFailure(val status: Int, body: String) : RuntimeException("HTTP $status ${body.take(300)}")

/** The spike's CLI talks to the isolated server only. S2 and S3 lift this on purpose, per command. */
fun requireSandbox(base: String): HttpUrl {
    val uri = URI(base)
    require(uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port == 4783) { "only the isolated server http://127.0.0.1:4783 is allowed" }
    return base.toHttpUrl()
}

/** HTTP side of one environment: descriptor, token exchange, ticket. */
class Environment(val base: HttpUrl, private val stateFile: Path) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun descriptor(): JsonObject = getJson("/.well-known/t3/environment", bearer = null)

    /** Exchanges a one-time pairing token for an access token and keeps it in [stateFile] (git-ignored). */
    fun pair(token: String): JsonObject {
        val form = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
            .add("subject_token", token)
            .add("subject_token_type", "urn:t3:params:oauth:token-type:environment-bootstrap")
            .add("requested_token_type", "urn:ietf:params:oauth:token-type:access_token")
            .add("client_label", "Tern Code CLI (unofficial)")
            .add("client_device_type", "mobile")
            .add("client_os", "Android")
            .build()
        val result = execute(Request.Builder().url(url("/oauth/token")).post(form)).let(::parse)
        Files.createDirectories(stateFile.parent)
        Files.writeString(stateFile, buildJsonObject { put("access_token", result.getValue("access_token").jsonPrimitive.content) }.toString())
        return JsonObject(result - "access_token")
    }

    fun bearer(): String {
        check(Files.exists(stateFile)) { "not paired: run `tern pair <token>`" }
        return parse(Files.readString(stateFile)).getValue("access_token").jsonPrimitive.content
    }

    /** One-time socket URL with the official client's query flags and Tern Code's own identity (plan 4.4.8). */
    fun socketUrl(frameParts: Boolean = true, protocol: String = PROTOCOL): HttpUrl {
        val request = Request.Builder().url(url("/api/auth/websocket-ticket/rpc"))
            .header("authorization", "Bearer ${bearer()}")
            .post(ByteArray(0).toRequestBody())
        val ticket = parse(execute(request)).getValue("ticket").jsonPrimitive.content
        return url("/ws").newBuilder()
            .addQueryParameter("wsTicket", ticket)
            .addQueryParameter("clientSurface", "mobile")
            .addQueryParameter("clientAppVersion", "tern-0.0.1")
            .addQueryParameter("clientDeviceType", "phone")
            .addQueryParameter("clientOs", "Android")
            .addQueryParameter("orchestrationProtocol", protocol)
            .addQueryParameter("clientCapabilities", "settingsSecretReferences,httpUsageLimitSources")
            .apply { if (frameParts) addQueryParameter("frameParts", "1") }
            .build()
    }

    fun getText(path: String, gzip: Boolean = true): HttpBody {
        val request = Request.Builder().url(url(path)).header("authorization", "Bearer ${bearer()}").header(PROTOCOL_HEADER, PROTOCOL)
        if (!gzip) request.header("accept-encoding", "identity")
        http.newCall(request.header("user-agent", USER_AGENT).build()).execute().use { response ->
            val wire = response.networkResponse?.header("content-length")?.toLongOrNull()
            return HttpBody(response.code, response.body.string(), response.networkResponse?.header("content-encoding"), wire)
        }
    }

    private fun getJson(path: String, bearer: String?): JsonObject {
        val request = Request.Builder().url(url(path))
        if (bearer != null) request.header("authorization", "Bearer $bearer")
        return parse(execute(request))
    }

    private fun execute(request: Request.Builder): String =
        http.newCall(request.header("user-agent", USER_AGENT).build()).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw HttpFailure(response.code, body)
            body
        }

    private fun url(path: String): HttpUrl = requireNotNull(base.resolve(path))

    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}

class HttpBody(val status: Int, val text: String, val encoding: String?, val wireBytes: Long?)
