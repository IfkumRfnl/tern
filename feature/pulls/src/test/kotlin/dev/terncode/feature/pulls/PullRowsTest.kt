package dev.terncode.feature.pulls

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PullRowsTest {
    @Test
    fun `the host a row's link opens on is named`() {
        assertEquals("Open on GitHub", providerLabel("https://github.com/acme/web/pull/7"))
        assertEquals("Open on GitLab", providerLabel("https://git.example/group/web/-/merge_requests/3"))
        assertEquals("Open in browser", providerLabel("https://forge.test/acme/web/pulls/2"))
    }

    @Test
    fun `a row keeps only a web link`() {
        fun row(url: String) = rowOf("env-1", Json.parseToJsonElement("""{"projectId":"p","host":"github.com","repository":"acme/web","number":7,"title":"T","state":"open","url":"$url"}"""))
        assertEquals("https://github.com/acme/web/pull/7", row("https://github.com/acme/web/pull/7").url)
        assertEquals("", row("javascript:alert(1)").url)
    }
}
