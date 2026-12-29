// The labels and people of a tracker after T3 Code apps/mobile/src/features/issues (IssueAssigneesScreen.tsx,
// IssueLabelsScreen.tsx) and packages/contracts/src/issue.ts (IssueCandidates) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.issues

import androidx.compose.runtime.Immutable
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.icons.Icons
import dev.terncode.feature.pulls.Pick
import dev.terncode.feature.pulls.Picker
import dev.terncode.feature.pulls.Picks
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Somebody who can be assigned. [id]: how the tracker addresses them on a write, which is not always the login. */
@Immutable
data class Candidate(val id: String, val person: Person)

/** [searches]: the tracker has more people, and looks for them by a query. [isCut]: it has more than it said. */
internal class Candidates(val labels: List<Label>, val people: List<Candidate>, val searches: Boolean, val isCut: Boolean, val trouble: String?)

internal const val MORE_LABELS = "More labels exist than are listed here."
internal const val MORE_PEOPLE = "More people exist than are listed here."

/** [query] looks for people only. */
internal suspend fun MachineCalls.candidates(scope: IssueScope, query: String = ""): Candidates {
    val answer = ask("issues.candidates", buildJsonObject {
        scope.put(this)
        if (query.isNotBlank()) put("query", query)
    }, IssueModel.LONG)
    val json = answer.value
    return Candidates(
        json.list("labels").map { Label(it.words("name"), it.words("color")) },
        json.list("assignees").map { Candidate(it.words("id"), Person(it.words("login"), it.words("name"))) },
        json.flag("assigneeSearch"), json.flag("truncated"), answer.trouble(name),
    )
}

internal fun labelPicker(calls: MachineCalls, scope: IssueScope, isOn: (Label) -> Boolean): Picker<Label> = Picker(searches = false) { q ->
    val all = calls.candidates(scope, q)
    Picks(all.labels.map { Pick(it.name, it, it.name, on = isOn(it)) }, all.isCut, all.trouble)
}

/** [seen] hears of everybody who was said. */
internal fun assigneePicker(calls: MachineCalls, scope: IssueScope, seen: (Candidate) -> Unit = {}, isOn: (Candidate) -> Boolean): Picker<Candidate> {
    return Picker(searches = true) { q ->
        val all = calls.candidates(scope, q)
        all.people.forEach(seen)
        Picks(all.people.map { Pick(it.id, it, it.person.shown, it.person.login, Icons.User, isOn(it)) }, all.isCut || q.isEmpty() && all.searches, all.trouble, all.searches)
    }
}
