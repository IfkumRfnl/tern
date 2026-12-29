// Ported from T3 Code packages/shared/src/codexArtifactTemplates.ts (resolveCodexArtifactTemplate,
// codexArtifactTemplateUsePrompt, appendCodexArtifactTemplateUsePrompt) at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Codex's `::artifact-template{…}`: a template the agent offers. It shows as a link "Use template", which puts the
 * template's prompt at the end of the draft.
 */
object ArtifactTemplates {
    const val SCHEME = "t3-artifact-template:"

    private val LABELS = mapOf(
        "document" to "Document template", "presentation" to "Presentation template", "spreadsheet" to "Spreadsheet template",
        "site" to "Site template", "google-docs" to "Google Doc template", "google-slides" to "Google Slides template",
        "google-sheets" to "Google Sheet template", "image" to "Image template", "email" to "Email template", "slack" to "Slack template",
    )
    private val PROMPTS: Map<String, (String) -> String> = mapOf(
        "document" to { s -> "Create a document using this $s about…" },
        "presentation" to { s -> "Create a presentation using the $s template about…" },
        "spreadsheet" to { s -> "Create a spreadsheet using this $s about…" },
        "site" to { s -> "Create a Site using this $s about…" },
        "google-docs" to { s -> "Create a Google Doc using this $s about…" },
        "google-slides" to { s -> "Create a Google Slides presentation using this $s about…" },
        "google-sheets" to { s -> "Create a Google Sheet using this $s about…" },
        "image" to { s -> "Create an image using this $s of…" },
        "email" to { s -> "Draft an email using this $s about…" },
        "slack" to { s -> "Draft a Slack message using this $s about…" },
    )
    private val GALLERIES = setOf("imagegen", "product-design")
    private val DRIVE = Regex("^[A-Za-z]:[\\\\/]")
    private val UNC = Regex("^(?:\\\\\\\\[^\\\\]+\\\\[^\\\\]+|//[^/]+/[^/]+)")
    private val LABEL_MARKUP = Regex("[\\\\\\[\\]*_`~<&|$^]")

    /** The Markdown link of a template's attributes; null where they do not make one, and the directive stays as written. */
    fun markdown(attributes: Map<String, String?>): String? {
        val kind = attributes["artifact_kind"]?.takeIf { it in LABELS } ?: return null
        val name = attributes["display_name"]?.trim()?.ifEmpty { null } ?: return null
        val directory = attributes["skill_directory"] ?: return null
        val skill = attributes["skill_name"]?.takeIf { it.startsWith("artifact-template-") } ?: return null
        if (!(directory.startsWith("/") && !directory.startsWith("//")) && !DRIVE.containsMatchIn(directory) && !UNC.containsMatchIn(directory)) return null
        if (attributes.containsKey("gallery_kind") && attributes["gallery_kind"] !in GALLERIES) return null
        val prompt = PROMPTS.getValue(kind)("$$skill")
        val label = "Use template: $name · ${LABELS.getValue(kind)}".replace(LABEL_MARKUP, "\\\\$0")
        return "[$label](<$SCHEME${URLEncoder.encode(prompt, "UTF-8")}>)"
    }

    /** The prompt of a link made by [markdown]; null for any other address. */
    fun promptOf(address: String): String? =
        if (!address.startsWith(SCHEME)) null else runCatching { URLDecoder.decode(address.removePrefix(SCHEME), "UTF-8") }.getOrNull()

    /** T3 `appendCodexArtifactTemplateUsePrompt`: at the end of [draft], once. */
    fun append(draft: String, prompt: String): String {
        val trimmed = draft.trimEnd()
        val start = trimmed.length - prompt.length
        if (start >= 0 && trimmed.endsWith(prompt) && (start == 0 || trimmed[start - 1].isWhitespace())) return draft
        return draft + (if (draft.isNotEmpty() && !draft.last().isWhitespace()) " " else "") + prompt
    }
}
