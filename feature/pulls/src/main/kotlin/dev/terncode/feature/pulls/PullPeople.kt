package dev.terncode.feature.pulls

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.ask
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Somebody or a team who can be asked for a review. */
internal data class Reviewer(val id: String, val kind: String)

private suspend fun PullModel.reviewers(query: String): Picks<Reviewer> = ask("pullRequests.reviewerCandidates") { if (query.isNotEmpty()) put("query", query) }.let { a ->
    val all = a.value.list("candidates").map {
        val kind = it.words("kind")
        Pick("$kind:${it.words("id")}", Reviewer(it.words("id"), kind), it.words("login"), if (kind == "team") "Team" else it.words("name").ifEmpty { null }, on = it.flag("isRequested"))
    }
    Picks(all.sortedByDescending { it.on }, a.value.flag("truncated"), said(a, calls.name))
}

private suspend fun PullModel.labels(): Picks<String> = ask("pullRequests.labelCandidates").let { a ->
    Picks(a.value.list("candidates").map { Pick(it.words("name"), it.words("name"), it.words("name"), it.words("description").ifEmpty { null }, on = it.flag("isApplied")) }, a.value.flag("truncated"), said(a, calls.name))
}

/** T3's reviewers screen: people and teams to ask for a review; those taken back go first, then the new ones. */
internal fun askReviewers(model: PullModel, overlays: Overlays, p: Pull) {
    val can = p.json.at("capabilities").at("reviewers")
    if (!can.flag("listCandidates")) return overlays.ask("Ask for a review", "Reviewer login or ID", "Request review", about = "This host cannot list who may review.", exact = true) { id -> model.request(listOf(Reviewer(id.trim(), "user")), true) }
    overlays.pick("Ask for a review", Picker(can.flag("searchCandidates")) { model.reviewers(it) }, "Nobody can be asked here", "The host has more than are listed here. Find the others on its page.") { all ->
        model.request(all.filter { !it.second }.map { it.first.value }, false)
        model.request(all.filter { it.second }.map { it.first.value }, true)
    }
}

/** T3's labels screen: adding goes first, so that the row does not show empty between the two. */
internal fun pickLabels(model: PullModel, overlays: Overlays) = overlays.pick("Labels", Picker(searches = false) { model.labels() }, "This repository has no labels", "This repository has more labels than are listed here. Apply the rest on the host's page.") { all ->
    model.label(all.filter { it.second }.map { it.first.value }, true)
    model.label(all.filter { !it.second }.map { it.first.value }, false)
}

/** T3 `PULL_REQUEST_CHANGE_BATCH_LIMIT`. */
private const val BATCH = 25

private fun PullModel.request(who: List<Reviewer>, on: Boolean) = who.chunked(BATCH).forEach { some ->
    order("pullRequests.requestReviewers", if (on) "Review requested" else "Review request removed") {
        put("reviewers", JsonArray(some.map { r ->
            buildJsonObject {
                put("id", r.id)
                put("kind", r.kind)
            }
        }))
        put("requested", on)
    }
}

private fun PullModel.label(names: List<String>, on: Boolean) = names.chunked(BATCH).forEach { some ->
    order("pullRequests.setLabels") {
        put("labels", JsonArray(some.map { JsonPrimitive(it) }))
        put("applied", on)
    }
}
