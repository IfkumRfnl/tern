// The order and the rules of T3 Code apps/mobile/src/features/threads/use-composer-command-menu.ts and
// composerSlashSkillSearch.ts at 58a4e59, the `@` order of machines and projects at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer.search

import dev.terncode.feature.composer.model.CatalogModel
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.MentionHits
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.Models
import dev.terncode.feature.composer.model.Skill
import dev.terncode.feature.composer.model.SlashCommand
import java.util.Locale

/** What the popover offers for the word at the cursor. */
sealed interface Suggestion {
    /** The name in the row and what it says about it. */
    val label: String
    val about: String

    data class Command(val command: SlashCommand) : Suggestion {
        override val label get() = command.name
        override val about get() = command.about
    }

    data class SkillOf(val skill: Skill, val bySlash: Boolean) : Suggestion {
        override val label get() = if (bySlash) "skill:${skill.name}" else skill.shown
        override val about get() = skill.about
    }

    data class Model(val model: CatalogModel, override val about: String) : Suggestion {
        override val label get() = model.shown
    }

    data class Thread(val id: String, override val label: String, val reference: String, override val about: String) : Suggestion

    /** A pull request of the project, for a `#` word: picked, it goes with the message as a context chip, as in T3. */
    data class Pull(
        val number: Int, val title: String, val url: String, val head: String, val base: String, val state: String, val isDraft: Boolean,
        val host: String, val repository: String, val updatedAt: String, val otherRepository: Boolean = false,
    ) : Suggestion {
        override val label get() = "#$number"
        override val about get() = listOfNotNull(if (isDraft) "Draft" else state, repository.takeIf { otherRepository }, title).joinToString(" · ")

        /** The same one, whatever machine says it. */
        val key: String get() = "${host.trim().lowercase(Locale.ROOT)}/${repository.trim().lowercase(Locale.ROOT)}#$number"
    }

    /** A project of the machine: named as its folder, as T3's `@` does. */
    data class Project(override val label: String, val path: String) : Suggestion {
        override val about get() = path
    }

    /** Another machine: it goes with the message as a context record, for the agent to link or to move to. */
    data class Machine(val id: String, override val label: String) : Suggestion {
        override val about get() = "Machine"
    }

    data class Path(val path: String, val folder: Boolean) : Suggestion {
        override val label get() = path.trimEnd('/').substringAfterLast('/')
        override val about get() = path.trimEnd('/').substringBeforeLast('/', "")
    }
}

private const val MOST = 20

/** Best first. The popover shows the best one nearest to the thumb. */
fun suggestions(trigger: Trigger?, state: ComposerState): List<Suggestion> = when (trigger?.kind) {
    null -> emptyList()
    TriggerKind.PullRequest -> state.suggest.hits?.takeIf { it.pullsFor == trigger.query }?.pulls.orEmpty()
    TriggerKind.Slash -> slash(trigger, state)
    TriggerKind.Skill -> skills(trigger.query, if (trigger.expands) state.suggest.skills.filter(::hasFile) else state.suggest.skills)
    TriggerKind.Path -> mentions(trigger.query, state)
}.take(MOST)

/** Agents expand commands only at the start of a message; `/model` is the app's own and works anywhere. */
private fun slash(trigger: Trigger, state: ComposerState): List<Suggestion> {
    val query = folded(trigger.query)
    val offered = state.suggest.commands.filter { it.anywhere || trigger.atStart }
    val commands = offered.filter { query in folded(it.name) }.map { Suggestion.Command(it) }
    val skills = invocable(state.suggest.skills)
        .mapNotNull { s -> scoreSlashSkill(s, query)?.let { it to s } }
        .sortedBy { it.first }.map { Suggestion.SkillOf(it.second, bySlash = true) }
    // Antigravity runs a command of that name by itself, so there the skill gives way (T3 `dedupeSlashMenuItems`).
    if (state.models.catalog.instance(state.run.model.instanceId)?.driver == "antigravity") {
        val own = commands.mapTo(HashSet()) { normalized(it.command.name) }
        return commands + skills.filter { normalized(it.skill.name) !in own }
    }
    val named = skills.mapTo(HashSet()) { normalized(it.skill.name) }
    return commands.filter { normalized(it.command.name) !in named } + skills
}

private val Remote = Regex("^[a-z][a-z\\d+.-]*://", RegexOption.IGNORE_CASE)

/** Its instructions are a file of the machine's (T3 `providerSkillHasFile`), so `:name` can put them into the message. */
internal fun hasFile(s: Skill): Boolean = !s.path.isNullOrEmpty() && !Remote.containsMatchIn(s.path)

private fun invocable(all: List<Skill>) = all.filter { it.enabled && it.userInvocable }.distinctBy { normalized(it.name) }

private val ByNameFuzzy = MatchBases(0, 2, 4, 6, 100, markers = "-_/")
private val ByShownFuzzy = MatchBases(1, 3, 5, 7, 110)
private val ByShort = MatchBases(20, 22, 24, 26)
private val ByLong = MatchBases(30, 32, 34, 36)

internal fun scoreSlashSkill(skill: Skill, query: String): Int? {
    if (!skill.enabled) return null
    val q = folded(query)
    val words = if (q == "skill") "" else q.removePrefix("skill:")
    if (words.isEmpty()) return 0
    return listOfNotNull(
        scoreMatch(folded(skill.name), words, ByNameFuzzy),
        scoreMatch(folded(skill.displayName.orEmpty()), words, ByShownFuzzy),
        scoreMatch(folded(skill.shortDescription.orEmpty()), words, ByShort),
        scoreMatch(folded(skill.description.orEmpty()), words, ByLong),
    ).minOrNull()
}

private fun skills(query: String, all: List<Skill>): List<Suggestion> {
    val offered = invocable(all)
    val q = normalized(query)
    if (q.isEmpty()) return offered.map { Suggestion.SkillOf(it, bySlash = false) }
    return offered.mapNotNull { s -> scoreSkill(s, q)?.let { it to s } }
        .sortedWith(compareBy({ it.first }, { it.second.shown.lowercase(Locale.ROOT) }, { it.second.name }))
        .map { Suggestion.SkillOf(it.second, bySlash = false) }
}

private fun scoreSkill(skill: Skill, q: String): Int? = listOfNotNull(
    scoreMatch(folded(skill.name), q, ByNameFuzzy),
    scoreMatch(folded(skill.shown), q, ByShownFuzzy),
    scoreMatch(folded(skill.shortDescription.orEmpty()), q, ByShort),
    scoreMatch(folded(skill.description.orEmpty()), q, ByLong),
).minOrNull()

/** Threads, machines, models, projects, then files, as in T3. Models are ranked here, the rest come from the machine. */
private fun mentions(query: String, state: ComposerState): List<Suggestion> {
    val hits = state.suggest.hits?.takeIf { it.query == query } ?: MentionHits(query)
    return hits.threads + hits.machines + mentionedModels(state.models, query) + hits.projects + hits.paths
}

private fun mentionedModels(models: Models, query: String): List<Suggestion> {
    if (query.length < 2) return emptyList()
    val offered = models.catalog.models.filter {
        !it.unavailable && it.key !in models.hidden && models.catalog.instance(it.key.instanceId)?.ready == true
    }
    return rankModelMentions(offered, query) { searchable(models, it) }.map { m ->
        val provider = models.catalog.instance(m.key.instanceId)?.name.orEmpty()
        Suggestion.Model(m, listOfNotNull(provider, m.subProvider).joinToString(" · "))
    }
}

/** Mentions look at the instance's own name, the picker at the kind of agent and the instance. */
fun searchable(models: Models, m: CatalogModel): SearchableModel {
    val instance = models.catalog.instance(m.key.instanceId)
    return SearchableModel(
        m.name,
        instance?.driver.orEmpty(),
        listOfNotNull(instance?.provider, instance?.name).distinct().joinToString(" "),
        m.key.model,
        m.shortName,
        m.subProvider,
        ModelKey(m.key.instanceId, m.key.model) in models.favorites,
    )
}
