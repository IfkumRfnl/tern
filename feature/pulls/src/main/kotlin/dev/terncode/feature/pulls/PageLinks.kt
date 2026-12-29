// Links and pictures that a host's text writes without the host, ported from T3 Code
// packages/client-runtime/src/pullRequestReferences.ts (resolveChangeRequestMediaUrl, withHttpsScheme,
// resolveRelativeArtifactLink) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import dev.terncode.feature.prose.ProsePicture
import dev.terncode.feature.prose.ProsePictures
import java.net.URI

/** Against the page they stand on, never a path of this phone or the machine. [url]: the page's address. */
class PageLinks(private val provider: String, private val url: String) {
    fun resolve(href: String): String {
        val h = href.trim().removeSurrounding("<", ">")
        if (h.startsWith("//") && h.getOrNull(2).let { it != '/' && it != '\\' }) return "https:$h"
        // GitHub leaves `../` in its text as written, so it is of the page's own address.
        val ofPage = provider == "github" && h.startsWith("../")
        if (!ofPage && !(h.startsWith("/") && h.getOrNull(1).let { it != '/' && it != '\\' })) return href
        // GitLab's uploads are of the repository, not of the host.
        val repository = if (provider == "gitlab" && h.startsWith("/uploads/")) REPOSITORY.find(url)?.groupValues?.get(1) else null
        if (repository != null) return repository + h
        return runCatching { URI(url).resolve(URI(h.replace(" ", "%20"))).toString() }.getOrNull()?.takeIf { it.startsWith("http") } ?: href
    }

    companion object {
        private val REPOSITORY = Regex("^(https?://[^/]+/.+?)/-/(?:merge_requests|issues|work_items)/\\d+")
        private val SCHEME = Regex("^(?:[a-z][a-z\\d+.-]*:|//)", RegexOption.IGNORE_CASE)

        /** A link in an artifact's text: of the artifact's own address and never off its host. Null: it is a whole address. */
        fun ofArtifact(href: String, artifact: String): String? {
            if (href.isEmpty() || SCHEME.containsMatchIn(href)) return null
            val base = runCatching { URI(artifact) }.getOrNull() ?: return null
            val link = runCatching { base.resolve(URI(href)) }.getOrNull() ?: return null
            return link.toString().takeIf { link.scheme == base.scheme && link.rawAuthority == base.rawAuthority }
        }
    }
}

/** The pictures of a page's text, their addresses made whole. */
class PagePictures(private val under: ProsePictures, private val links: PageLinks) : ProsePictures by under {
    override fun of(href: String): ProsePicture? = under.of(links.resolve(href))
}

/** The app's [PullHost] for the text of one pull request. */
internal class PageHost(private val under: PullHost, private val links: PageLinks) : PullHost by under {
    override fun link(address: String) = under.link(links.resolve(address))
    override val pictures: ProsePictures? = under.pictures?.let { PagePictures(it, links) }
}
