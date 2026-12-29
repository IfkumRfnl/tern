// Files attached to answers follow T3 Code apps/mobile/src/state/question-attachments.ts and use-selected-thread-requests.ts
// (attachmentsByQuestionId) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.isChoiceAnswer
import dev.terncode.feature.inbox.model.ThreadKey

/** The files attached to the answers of a thread's questions: one field of the attachment desk per question. */
internal object QuestionFiles {
    fun key(thread: ThreadKey, requestId: String, questionId: String) = "${Drafts.key(thread.environmentId, thread.threadId)}#question/$requestId/$questionId"

    /** What stands attached to each question of [r]. */
    fun of(backend: Backend, thread: ThreadKey, r: QuestionsRequest): Map<String, List<Attachment>> =
        r.questions.associate { q -> q.id to backend.attachments[key(thread, r.id, q.id)] }.filterValues { it.isNotEmpty() }

    /** Null when the answer can go; else what the user is told (T3: "Attachments are not ready"). */
    fun notReady(answer: RequestAnswer): String? =
        if (answer is RequestAnswer.Answers && answer.files.values.flatten().any { it.remoteId == null }) "Attachments are not ready: wait for uploads to finish, or retry failed uploads" else null

    /**
     * T3 e7a610766 (`moveQuestionAttachmentsToThread`): the files of a question answered by a choice move to the thread's own draft,
     * all or nothing, and the answer goes without them. Null, after saying why, when there is no room for them there.
     */
    fun setAside(backend: Backend, thread: ThreadKey, r: QuestionsRequest, answer: RequestAnswer): RequestAnswer? {
        if (answer !is RequestAnswer.Answers) return answer
        val aside = r.questions.filter { q -> answer.files[q.id].orEmpty().isNotEmpty() && q.isChoiceAnswer(answer.byQuestion[q.id]) }.map { it.id }
        if (aside.isEmpty()) return answer
        val draftKey = Drafts.key(thread.environmentId, thread.threadId)
        if (backend.attachments[draftKey].size + aside.sumOf { answer.files.getValue(it).size } > AttachDesk.MOST) {
            backend.notice("Too many attachments: the message field has no room for the files of the chosen answer")
            return null
        }
        for (questionId in aside) {
            val holder = "aside-${r.id}/$questionId"
            val taken = backend.attachments.take(key(thread, r.id, questionId), holder, answer.files.getValue(questionId), thread.environmentId)
            backend.attachments.give(holder, draftKey, thread.environmentId, taken)
        }
        return answer.copy(files = answer.files - aside.toSet())
    }

    /**
     * [requestId] closed without an answer: its files go with the next message (T3 `returnUnsentAnswersToThreadDraft`). One that is still
     * on its way to the machine, or finds no room, is dropped with the question.
     */
    fun giveBack(backend: Backend, thread: ThreadKey, requestId: String) {
        val draftKey = Drafts.key(thread.environmentId, thread.threadId)
        // By what is attached: the request itself may not have been seen since the app started.
        for (from in backend.attachments.fields(key(thread, requestId, ""))) {
            val all = backend.attachments[from]
            if (all.isEmpty()) continue
            val room = (AttachDesk.MOST - backend.attachments[draftKey].size).coerceAtLeast(0)
            val ready = all.filter { it.remoteId != null }.take(room)
            if (ready.isNotEmpty()) {
                val holder = "back-$requestId/${from.substringAfterLast('/')}"
                backend.attachments.give(holder, draftKey, thread.environmentId, backend.attachments.take(from, holder, ready, thread.environmentId))
            }
            val left = all.filter { a -> ready.none { it.id == a.id } }
            left.forEach { backend.attachments.remove(it.id) }
            if (left.isNotEmpty()) backend.notice(if (left.size == 1) "A file of the closed question was left out" else "${left.size} files of the closed question were left out")
        }
    }

    /** The answer went with its files: they leave the fields, and stay on the machine, which has them now. */
    fun given(backend: Backend, thread: ThreadKey, requestId: String, answer: RequestAnswer) {
        if (answer !is RequestAnswer.Answers || answer.files.isEmpty()) return
        val holder = "answer-$requestId"
        for ((questionId, files) in answer.files) backend.attachments.take(key(thread, requestId, questionId), holder, files, thread.environmentId)
        backend.attachments.dropped(holder, thread.environmentId)
    }
}
