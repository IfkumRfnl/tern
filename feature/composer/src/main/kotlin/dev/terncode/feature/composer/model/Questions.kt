// The answer rules are ported from T3 Code packages/client-runtime/src/state/pendingUserInput.ts at 58a4e59, and its
// minSelections rule at 3c7d5356 (#48334), and its attachment rules (attachmentCount, attachmentsBlocked) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer.model

import androidx.compose.runtime.Immutable
import dev.terncode.feature.composer.field.PastedKeys

/** What has been put in for one question so far. [files] attached to it; [blocked] while one of them is not on the machine yet. */
@Immutable
data class DraftAnswer(val selected: List<String> = emptyList(), val custom: String? = null, val files: Int = 0, val blocked: Boolean = false)

/**
 * What was put in for [question] and not sent yet. [own]: [custom] is the user's, not what the question came with.
 * [isPrivate]: it holds a key, and is kept in memory only.
 */
@Immutable
data class KeptAnswer(val question: String, val selected: List<String> = emptyList(), val custom: String? = null, val own: Boolean = false, val isPrivate: Boolean = false) {
    /** The user's own words, or null. */
    val words: String? get() = custom?.takeIf { own }?.trim()?.takeIf { it.isNotEmpty() }

    override fun toString() = "KeptAnswer"
}

/** Values stay exact, spaces included. Only choices without a value go by their label. */
private fun Question.offered(value: String): String? {
    if (choices.any { it.value == value }) return value
    val label = value.trim()
    return label.takeIf { l -> l.isNotEmpty() && choices.any { it.value == null && it.label.trim() == l } }
}

val QuestionChoice.answer: String get() = value ?: label.trim()

private fun Question.selected(draft: DraftAnswer): List<String> = draft.selected.mapNotNull { offered(it) }.distinct()

fun Question.resolve(draft: DraftAnswer = DraftAnswer()): QuestionAnswer? {
    if (draft.blocked) return null
    // Words cannot stand in for a required minimum of checked choices.
    val selectionsRequired = rules.multi && rules.required == true && rules.minSelections != null
    val custom = when {
        !rules.allowsOther -> null
        rules.initial != null -> draft.custom
        else -> draft.custom?.trim()?.takeIf { it.isNotEmpty() }
    }
    if (!custom.isNullOrEmpty() && !selectionsRequired) return QuestionAnswer.One(custom)
    if (rules.required == false && choices.isEmpty()) return QuestionAnswer.One("")
    val picked = selected(draft)
    // Files alone answer a question that takes words of its own.
    val fallback = custom?.let { QuestionAnswer.One(it) } ?: if (rules.allowsOther && draft.files > 0) QuestionAnswer.One("") else null
    if (!rules.multi) return picked.firstOrNull()?.let { QuestionAnswer.One(it) } ?: fallback
    // Checking nothing answers "none of these" unless the provider wants a choice.
    if (picked.isEmpty()) return if (selectionsRequired) null else fallback ?: if (rules.required == true) null else QuestionAnswer.Many(emptyList())
    return if (picked.size >= (rules.minSelections ?: 1)) QuestionAnswer.Many(picked) else null
}

/**
 * T3 e7a610766: a choice replaces the question's own answer, so files attached to it do not go with the choice (they are set
 * aside to the thread's draft). Only a question that takes words of its own has files to set aside.
 */
fun Question.isChoiceAnswer(answer: QuestionAnswer?): Boolean = rules.allowsOther && when (answer) {
    is QuestionAnswer.One -> answer.text.isNotEmpty() && offered(answer.text) == answer.text
    is QuestionAnswer.Many -> answer.texts.isNotEmpty() && answer.texts.all { offered(it) == it }
    null -> false
}

fun Question.isSelected(draft: DraftAnswer, choice: QuestionChoice): Boolean {
    if (rules.allowsOther && !draft.custom.isNullOrBlank()) return false
    val value = offered(choice.answer) ?: return false
    return value in selected(draft)
}

fun Question.toggled(draft: DraftAnswer, choice: QuestionChoice): DraftAnswer {
    val value = offered(choice.answer) ?: return draft
    if (!rules.multi) return DraftAnswer(listOf(value), "")
    val now = selected(draft)
    return DraftAnswer(if (value in now) now - value else now + value, "")
}

fun Question.withCustom(draft: DraftAnswer, text: String): DraftAnswer {
    if (!rules.allowsOther) return draft
    val keep = rules.initial == null && text.isBlank()
    return DraftAnswer(if (keep) selected(draft) else emptyList(), text)
}

/** Every answer, or null while a question still needs one. An optional single choice left open is skipped. */
fun allAnswers(questions: List<Question>, drafts: Map<String, DraftAnswer>): Map<String, QuestionAnswer>? {
    val out = LinkedHashMap<String, QuestionAnswer>()
    for (q in questions) {
        val draft = drafts[q.id] ?: DraftAnswer()
        val answer = q.resolve(draft)
        if (answer != null) out[q.id] = answer else if (q.rules.required != false || draft.blocked) return null
    }
    return out
}

/**
 * The answers put in so far, every question of a request at once, as T3's card has them. A question that comes with
 * words of its own starts with them (T3 `seedUserInputDraftAnswers`). Every change is a new object.
 */
@Immutable
data class QuestionForm(val questions: List<Question>, val drafts: Map<String, DraftAnswer> = seeds(questions)) {
    val answers: Map<String, QuestionAnswer>? get() = allAnswers(questions, drafts)

    /** With the files attached to each question: they count as an answer, and one still uploading holds Submit. */
    fun answers(files: Map<String, List<Attachment>>): Map<String, QuestionAnswer>? = if (files.isEmpty()) answers else allAnswers(
        questions,
        questions.associate { q -> q.id to draft(q).let { d -> files[q.id].orEmpty().let { f -> d.copy(files = f.size, blocked = f.any { it.remoteId == null }) } } },
    )

    fun draft(q: Question): DraftAnswer = drafts[q.id] ?: DraftAnswer()

    /** The user's own words for [q], not those the question came with; null when there are none. */
    fun typed(q: Question): String? = drafts[q.id]?.custom?.takeIf { it != q.rules.initial }?.trim()?.takeIf { it.isNotEmpty() }

    fun toggle(q: Question, choice: QuestionChoice) = put(q, q.toggled(draft(q), choice))

    fun write(q: Question, text: String) = put(q, q.withCustom(draft(q), text))

    /** What was put in so far, without what the questions came with. */
    fun keep(): Map<String, KeptAnswer> = questions.mapNotNull { q ->
        val d = drafts[q.id] ?: return@mapNotNull null
        if (d.selected.isEmpty() && d.custom.orEmpty() == q.rules.initial.orEmpty()) return@mapNotNull null
        q.id to KeptAnswer(q.text, d.selected, d.custom, typed(q) != null, d.custom?.let(PastedKeys::isIn) == true)
    }.toMap()

    /** With what was put in before, for the questions that still ask the same. */
    fun with(kept: Map<String, KeptAnswer>): QuestionForm = if (kept.isEmpty()) this else copy(
        drafts = drafts + questions.mapNotNull { q ->
            val k = kept[q.id]?.takeIf { it.question == q.text } ?: return@mapNotNull null
            q.id to DraftAnswer(k.selected, k.custom.takeIf { q.rules.allowsOther })
        },
    )

    private fun put(q: Question, d: DraftAnswer) = copy(drafts = drafts + (q.id to d))

    private companion object {
        fun seeds(questions: List<Question>): Map<String, DraftAnswer> =
            questions.filter { it.rules.allowsOther && it.rules.initial != null }.associate { it.id to DraftAnswer(custom = it.rules.initial) }
    }
}
