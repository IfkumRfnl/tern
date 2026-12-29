// The agent's tasks on a pull request, as T3 Code's PR screen offers them at 2fe9f932 (MIT, see NOTICE):
// apps/mobile/src/features/pull-requests/usePullRequestAgentActions.ts (start, the thread menu) and PullRequestAgentRow.tsx.
package dev.terncode.feature.pulls

import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose

private fun iconOf(task: AgentTask): IconShape = when (task) {
    AgentTask.Ask -> Icons.Compose
    AgentTask.Explain -> Icons.Plan
    AgentTask.Feedback -> Icons.Check
    AgentTask.Conflicts -> Icons.Branch
    AgentTask.Watch -> Icons.Eye
}

/** What the agent may be asked to do with it; only what may be done now is offered. */
internal fun agentMenu(model: PullModel, p: Pull, overlays: Overlays, host: PullHost, filePath: String? = null) {
    val offered = AgentTasks.actions(p, host.canWatch).filter { it.enabled }
    overlays.choose("Ask the agent", offered.map { Choice(it.task, it.title, icon = iconOf(it.task)) }, find = false) { task -> agentTask(model, p, task, offered.first { it.task == task }.title, overlays, host, filePath) }
}

/** In the one linked thread that is active, else in the one the user picks, or in a new thread. */
internal fun agentTask(model: PullModel, p: Pull, task: AgentTask, title: String, overlays: Overlays, host: PullHost, filePath: String? = null) {
    val threads = model.linked
    if (!AgentTasks.choosesThread(threads)) return start(p, task, AgentTasks.thread(threads), host, filePath)
    val choices = AgentTasks.threadChoices(threads, task, canAsk = true).filter { it.enabled }
    overlays.choose(title, choices.map { Choice(it.id.orEmpty(), if (it.settled) "Settled: ${it.title}" else it.title, it.about, if (it.id == null) Icons.Plus else Icons.Thought) }, find = false) { id ->
        start(p, task, if (id.isEmpty()) null else AgentTasks.thread(threads, id), host, filePath)
    }
}

private fun start(p: Pull, task: AgentTask, thread: LinkedThread?, host: PullHost, filePath: String?) {
    // An archived thread is only opened: the work goes to a new one.
    if (task == AgentTask.Ask && thread?.archived == true) return host.thread(thread.id)
    host.agent(p, task, thread?.takeIf { !it.archived }, filePath)
}
