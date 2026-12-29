package dev.terncode.protocol.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Values nested in records and items. Their ids are plain strings even with an id table.

/**
 * [strength]: "strong" when the provider names the task for sure; only such a task can be stopped by itself. [driver]: the
 * provider's driver ("opencode", ...).
 */
@Serializable
data class NativeRef(val nativeId: String? = null, val strength: String? = null, val driver: String? = null)

@Serializable
data class RemoteChild(val environmentId: String = "", val threadId: String = "", val label: String? = null, val title: String? = null)

@Serializable
data class ModelSwitch(val from: ModelSelection = ModelSelection(), val to: ModelSelection = ModelSelection())

@Serializable
data class PlanStep(val id: String, val text: String, val status: String, val durationAnchorAt: String? = null, val durationMs: Long? = null)

@Serializable
data class Question(
    val id: String,
    val header: String = "",
    val question: String = "",
    val options: List<Option> = emptyList(),
    val multiSelect: Boolean = false,
    /** The fewest options a non-empty multi-select answer may check (T3 #48334). */
    val minSelections: Int? = null,
    val allowCustomAnswer: Boolean? = null,
    val initialAnswer: String? = null,
    val required: Boolean? = null,
) {
    @Serializable
    data class Option(val label: String, val description: String = "", val value: String? = null, val preview: String? = null)
}

@Serializable
data class FileSearchResult(val fileName: String = "", val line: Int? = null, val column: Int? = null, val preview: String? = null)

@Serializable
data class WebSearchResult(val title: String? = null, val url: String? = null, val snippet: String? = null)

@Serializable
data class CheckpointFile(val path: String, val kind: String = "", val additions: Int = 0, val deletions: Int = 0)

/** Sent only when the wire carries a prefix of the files; the totals cover the full list. */
@Serializable
data class CheckpointFileTotals(val count: Int = 0, val additions: Int = 0, val deletions: Int = 0)

@Serializable
data class Failure(
    @SerialName("class") val kind: String = "unknown",
    val message: String = "",
    val code: String? = null,
    val retryable: Boolean? = null,
    val resetAt: String? = null,
    val verificationUrl: String? = null,
)

@Serializable
data class Attachment(
    val id: String = "",
    val type: String = "",
    val name: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val source: RawJson? = null,
)
