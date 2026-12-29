// Media of a private repository, loaded as T3 Code loads it: ported from packages/source-control-github/src/shared/gitHubMedia.ts
// (gitHubMediaUrl), apps/mobile/src/features/pull-requests/pullRequestMediaSource.ts (pullRequestMediaSource,
// pullRequestMediaUri) and packages/contracts/src/assets.ts (SOURCE_CONTROL_MEDIA_ASSET) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import java.net.URI
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where a pull request's media are read from: its project's folder on the machine, and the pull request's repository. */
internal class ForgePlace(val cwd: String, val repository: String)

/**
 * A private repository serves its media (GitHub's `user-attachments`, a file of the repository) only to a request that
 * carries a credential. The phone has none and gets none: the machine fetches them with the one its forge driver holds
 * for the project (`assets.createUrl` of a `github-media` resource). A machine that will not is passed by, and the phone
 * fetches the address itself, as T3 does: public media still show.
 */
internal object ForgeMedia {
    /** The wire tag; it names GitHub because GitHub had it first. */
    private const val TAG = "github-media"

    private val WEB_HOSTS = setOf("github.com", "www.github.com")
    private const val RAW_HOST = "raw.githubusercontent.com"
    private const val LFS_HOST = "media.githubusercontent.com"
    private val ATTACHMENT = Regex("^/user-attachments/assets/[\\w-]+$")
    private val LEGACY_ATTACHMENT = Regex("^/[^/]+/[^/]+/assets/\\d+/[\\w-]+$")
    private val REPOSITORY_FILE = Regex("^/([^/]+)/([^/]+)/(?:raw|blob)/(.*[^/])$")

    /** GitLab's uploads (packages/source-control-gitlab/src/shared/gitLabMedia.ts at bd8b92385), on any host: the path tells them. */
    private val UPLOAD = Regex("^/(?:-/project/\\d+|((?:[\\w.-]+/)*[\\w.-]+))/uploads/[0-9a-f]{32}/[^/]+$", RegexOption.IGNORE_CASE)

    /**
     * `gitHubMediaUrl(...).fetchUrl`: the one address of media a credential decides on, null for any other. Signed
     * addresses (`private-user-images`, `objects.githubusercontent.com`) load on their own and are not claimed.
     */
    fun fetchUrl(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "https") return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return when {
            host == RAW_HOST || host == LFS_HOST -> "https://$host$path$query"
            UPLOAD.find(path)?.let { "-" !in it.groupValues[1].split('/') } == true -> if (uri.rawUserInfo != null) null else "https://${uri.rawAuthority.lowercase()}$path"
            host !in WEB_HOSTS -> null
            ATTACHMENT.matches(path) || LEGACY_ATTACHMENT.matches(path) -> "https://github.com$path"
            else -> REPOSITORY_FILE.find(path)?.destructured?.let { (owner, repo, rest) -> "https://$RAW_HOST/$owner/$repo/$rest" }
        }
    }

    /** What the machine is asked for; null where the address is no forge's media or the place is not known. */
    fun resource(url: String, place: ForgePlace?): JsonObject? {
        if (place == null || place.cwd.isBlank()) return null
        val fetch = fetchUrl(url) ?: return null
        return buildJsonObject {
            put("_tag", TAG)
            put("cwd", place.cwd)
            put("url", fetch)
            if (place.repository.isNotBlank()) put("repository", place.repository)
        }
    }
}
