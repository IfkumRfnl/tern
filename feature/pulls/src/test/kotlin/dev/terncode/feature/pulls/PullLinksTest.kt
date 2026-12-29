package dev.terncode.feature.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PullLinksTest {
    private val links = PullLinks.of(PullKey("e", "p", "github.com", "acme/rocket", 7))!!

    @Test
    fun `references in prose link to the right place, code and links stay as written`() {
        val body = "Fixes #12 and other/lib#3 by @ana at deadbeef1 :tada:\n" +
            "See `#12` and [#4](https://example.test/4) or https://github.com/acme/rocket/pull/5#issuecomment-1\n" +
            "```\n#12 @ana\n```"
        assertEquals(
            "Fixes [#12](https://github.com/acme/rocket/issues/12) and [other/lib#3](https://github.com/other/lib/issues/3) by " +
                "[@ana](https://github.com/ana) at [deadbee](https://github.com/acme/rocket/commit/deadbeef1) 🎉\n" +
                "See `#12` and [#4](https://example.test/4) or https://github.com/acme/rocket/pull/5#issuecomment-1\n" +
                "```\n#12 @ana\n```",
            links.markdown(body),
        )
    }

    @Test
    fun `no GitHub links for another host`() {
        assertNull(PullLinks.of(PullKey("e", "p", "gitlab.com", "acme/rocket", 7)))
    }

    @Test
    fun `a GitLab merge request links by GitLab's grammar against its own repository`() {
        val key = PullKey("e", "p", "gitlab.example.test", "group/sub/rocket", 7)
        val gitlab = PullLinks.of(key, "gitlab", "https://gitlab.example.test/group/sub/rocket/-/merge_requests/7")!!
        assertEquals(
            "[#12](https://gitlab.example.test/group/sub/rocket/-/issues/12) and [!3](https://gitlab.example.test/group/sub/rocket/-/merge_requests/3) " +
                "and [lib!4](https://gitlab.example.test/group/sub/lib/-/merge_requests/4) 🎉",
            gitlab.markdown("#12 and !3 and lib!4 :tada:"),
        )
    }

    @Test
    fun `GitHub Enterprise links on its own server`() {
        val key = PullKey("e", "p", "git.corp.test", "acme/rocket", 7)
        val ghe = PullLinks.of(key, "github", "https://git.corp.test/acme/rocket/pull/7")!!
        assertEquals("[#12](https://git.corp.test/acme/rocket/issues/12)", ghe.markdown("#12"))
    }
}
