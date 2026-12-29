// Ported from T3 Code packages/client-runtime/src/work-log/userInput.ts (`getQuestionAnswerHistory`, `getQuestionTextPreview`)
// and packages/shared/src/questionAnswers.ts (`stripAttachmentPathLines`) at bd8b92385, MIT, see NOTICE.
package dev.terncode.feature.thread.model

import androidx.compose.runtime.Immutable
import dev.terncode.feature.thread.view.AttachmentMark

/** A question with what was answered, empty where nothing was. */
@Immutable
data class Answered(val question: String, val text: String, val files: List<AttachmentMark> = emptyList()) {
    companion object {
        const val NONE = "None selected"

        /** The machine tells the agent where the [files] lie, one line each at the end: "Attached image "a.png": "/…/<id>.png"". Nobody typed that. */
        fun withoutPaths(text: String, files: List<AttachmentMark>): String {
            if (files.isEmpty()) return text
            val lines = text.split('\n')
            val from = lines.size - files.size
            if (from < 0 || !files.indices.all { isPath(lines[from + it], files[it]) }) return text
            return when {
                from == 0 -> ""
                from >= 2 && lines[from - 1].isEmpty() -> lines.take(from - 1).joinToString("\n")
                else -> text
            }
        }

        /** The file is stored under the attachment's id: a typed line that only looks alike stays. */
        private fun isPath(line: String, file: AttachmentMark): Boolean {
            if (file.id.isEmpty()) return false
            val path = PATH.matchEntire(line)?.groupValues?.get(1) ?: return false
            val name = path.substringAfterLast('/').substringAfterLast('\\')
            return name == file.id || name.startsWith("${file.id}.")
        }

        private val PATH = Regex("""Attached \w+ "(?:[^"\\]|\\.)*": "((?:[^"\\]|\\.)*)"(?: \(text extracted to: "(?:[^"\\]|\\.)*"\))?""")

        /** The questions in one line. */
        fun heading(all: List<Answered>): String = all.mapNotNull { oneLine(it.question).ifEmpty { null } }.joinToString(" · ").ifEmpty { "Answered" }

        /** The answers in one line; the files' names where nothing was written. */
        fun preview(all: List<Answered>): String =
            all.mapNotNull { oneLine(it.text).ifEmpty { null } }.joinToString(" · ").ifEmpty { all.flatMap { it.files }.joinToString(", ") { it.name } }

        /** As T3 copies it: each question over its answer and files. */
        fun copy(all: List<Answered>): String =
            all.map { a -> (listOf(a.question, a.text) + a.files.map { it.name }).filter { it.isNotBlank() }.joinToString("\n") }.filter { it.isNotEmpty() }.joinToString("\n\n")
    }
}
