package dev.terncode.connect

import java.io.IOException
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * OkHttp repeats some requests by itself: 503 with `Retry-After: 0`, 421, 408. A repeated sign-in attempt or token
 * exchange would be a second one nobody asked for. [seal] hides those statuses from OkHttp's follow-up logic and
 * [open] puts them back. [Once] is the backstop that also covers the socket upgrade, where network interceptors do
 * not run: OkHttp asks the cookie jar before every attempt, and the second one within a call is refused.
 */
internal object NoRepeat {
    private const val SEALED = "tern-sealed-status"
    private const val HIDDEN_AS = 500
    private val REPEATED = setOf(408, 421, 503)
    private val attempts = ThreadLocal<Int>()

    fun install(builder: OkHttpClient.Builder): OkHttpClient.Builder =
        builder.retryOnConnectionFailure(false).addInterceptor(open).addNetworkInterceptor(seal).cookieJar(Once)

    val open = Interceptor { chain ->
        attempts.set(0)
        val response = try { chain.proceed(chain.request()) } finally { attempts.remove() }
        val status = response.header(SEALED)?.toIntOrNull()?.takeIf { it in REPEATED && response.code == HIDDEN_AS }
        if (status == null) response else response.newBuilder().code(status).removeHeader(SEALED).build()
    }

    val seal = Interceptor { chain -> sealed(chain.proceed(chain.request())) }

    private fun sealed(response: Response): Response {
        val clean = response.newBuilder().removeHeader(SEALED)
        if (response.code in REPEATED) clean.code(HIDDEN_AS).header(SEALED, response.code.toString())
        return clean.build()
    }

    private object Once : CookieJar {
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val before = attempts.get() ?: return emptyList()
            if (before > 0) throw RepeatRefused()
            attempts.set(before + 1)
            return emptyList()
        }

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
    }

    class RepeatRefused : IOException("a silent repeat was refused")
}
