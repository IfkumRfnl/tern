// What can be set and what it is called follows T3 Code apps/mobile/src/features/settings (SettingsServerControlsRouteScreen,
// ThreadSettingsSections, BranchNamingSettings) and packages/contracts/src/settings.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.settings

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** One setting of a machine. [scoped]: a project can have its own. [capability]: shown only where the machine has it. */
internal sealed interface Spec {
    val key: String
    val title: String
    val about: String
    val scoped: Boolean
    val capability: String? get() = null

    class Switch(
        override val key: String, override val title: String, override val about: String, override val scoped: Boolean = false, override val capability: String? = null,
        /** What "on" is and what "off" is, where that is not true and false. */
        val on: JsonElement = JsonPrimitive(true), val off: JsonElement = JsonPrimitive(false), val isOn: (JsonElement?) -> Boolean = { (it as? JsonPrimitive)?.content == "true" },
    ) : Spec

    class Pick(override val key: String, override val title: String, override val about: String, val choices: List<Option>, override val scoped: Boolean = false, override val capability: String? = null) : Spec

    /** [long]: several lines. Shown only while [whenKey] is [whenValue]. */
    class Words(override val key: String, override val title: String, override val about: String, override val scoped: Boolean = false, val long: Boolean = false, val whenKey: String? = null, val whenValue: String? = null) : Spec

    class Number(override val key: String, override val title: String, override val about: String, override val scoped: Boolean = false, val unit: String, val least: Int, val most: Int) : Spec
}

/** [value] null is JSON's null: what the project file or T3 itself says. */
internal class Option(val value: String?, val title: String, val about: String = "") {
    val json: JsonElement get() = if (value == null) JsonNull else JsonPrimitive(value)
}

internal class SpecGroup(val title: String, val specs: List<Spec>)

enum class ServerPageKind(val title: String) { Threads("Threads"), SourceControl("Source control & issues"), Worktrees("Worktrees"), Maintenance("Maintenance"), Labs("Labs"), Access("Who may come in") }

internal object Specs {
    private val Access = listOf(
        Option("approval-required", "Ask", "Ask before commands and changes"),
        Option("auto-accept-edits", "Edits", "Accept changes of files, ask for the rest"),
        Option("auto", "Auto", "The agent decides what needs approval"),
        Option("full-access", "Full", "Never ask"),
    )

    fun of(kind: ServerPageKind): List<SpecGroup> = when (kind) {
        ServerPageKind.Threads -> threads
        ServerPageKind.SourceControl -> source
        ServerPageKind.Worktrees -> worktrees
        ServerPageKind.Maintenance -> maintenance
        ServerPageKind.Labs -> labs
        ServerPageKind.Access -> access
    }

    private val threads = listOf(
        SpecGroup(
            "New threads",
            listOf(
                Spec.Pick("defaultThreadEnvMode", "Where they work", "", listOf(Option(null, "As the project says", "t3.json of the repository, or its folder"), Option("local", "Current checkout", "The folder as it is"), Option("worktree", "New worktree", "A checkout of their own")), scoped = true),
                Spec.Pick("defaultRuntimeMode", "Access", "What agents may do without asking", Access, scoped = true),
            ),
        ),
        SpecGroup(
            "Agents",
            listOf(
                Spec.Pick("responseStreamingMode", "Answers appear", "", listOf(Option("turn", "After the turn", "When the agent has finished"), Option("paragraph", "By paragraph", "Each as it is done")), scoped = true),
                Spec.Switch("enableAgentBrowserAccess", "Browser for agents", "Agents may use the preview browser", scoped = true),
                Spec.Switch("enableAgentDeviceAccess", "Devices for agents", "Agents may use simulators and emulators", scoped = true),
                Spec.Switch("promptSuggestionsEnabled", "Suggest next prompt", "A predicted next message in the empty composer after a turn, where the agent can do that. Each is an extra cached request on your plan. Open threads may need a restart to pick up a change"),
                Spec.Pick("idleCompaction", "Compact idle threads", "", listOf(Option("onReturn", "When you return"), Option("beforeCacheExpires", "Before the cache expires", "Beta"), Option("off", "Never")), capability = "idleCompaction"),
            ),
        ),
        SpecGroup(
            "Usage limits",
            listOf(
                Spec.Switch("autoResumeLimitedThreads", "Resume when they reset", "Threads that a usage limit stopped go on by themselves"),
                Spec.Switch("snoozeLimitedThreads", "Snooze until they reset", "Such threads leave the list until then"),
            ),
        ),
        SpecGroup(
            "Settling",
            listOf(
                Spec.Switch("sidebarAutoSettleOnMerge", "Settle merged threads", "When their pull request is merged", scoped = true),
                Spec.Switch("sidebarAutoSettleAfterDays", "Settle quiet threads", "After some days without anything new", scoped = true, on = JsonPrimitive(7), off = JsonNull, isOn = { it is JsonPrimitive && it !is JsonNull }),
                Spec.Number("sidebarAutoSettleAfterDays", "Quiet days", "", scoped = true, unit = "days", least = 1, most = 365),
            ),
        ),
    )

    private val source = listOf(
        SpecGroup(
            "Pull requests",
            listOf(
                Spec.Switch("removeAgentCreditsOnMerge", "Remove agents' credits when merging", "From merge and squash messages; people stay", scoped = true),
            ),
        ),
        SpecGroup(
            "Repositories",
            listOf(
                Spec.Switch("defaultAutoPull", "Pull the default branch", "Keep it current while there are no local changes", scoped = true),
                Spec.Switch("ghqCloneLayout", "Clone into host folders", "Like github.com/owner/repo, as ghq does"),
            ),
        ),
    )

    private val worktrees = listOf(
        SpecGroup(
            "New worktrees",
            listOf(
                Spec.Switch("newWorktreesStartFromOrigin", "Start from the remote", "The latest commit of the base branch there, not the local one", scoped = true),
                Spec.Pick("worktreeSubmodules", "Submodules", "", listOf(Option(null, "As the project says"), Option("recursive", "All", "Also those inside others"), Option("top-level", "Top level only"), Option("none", "None", "A setup script fills them")), scoped = true),
            ),
        ),
        SpecGroup(
            "Branch names",
            listOf(
                Spec.Pick("branchNamingMode", "Named by", "", listOf(Option("static", "A prefix", "Yours, before the made-up name"), Option("semantic", "What it is", "feat/, fix/ and the like"), Option("custom", "Instructions", "The whole name as you describe it")), scoped = true),
                Spec.Words("branchNamePrefix", "Prefix", "Such as t3/. Empty for none.", scoped = true, whenKey = "branchNamingMode", whenValue = "static"),
                Spec.Words("branchNameInstructions", "Instructions", "How a branch is to be named", scoped = true, long = true, whenKey = "branchNamingMode", whenValue = "custom"),
            ),
        ),
    )

    private val maintenance = listOf(
        SpecGroup(
            "Updates",
            listOf(
                Spec.Switch("enableProviderUpdateChecks", "Look for newer agents", "New models may not appear without it"),
                Spec.Switch("continueThreadsAfterServerUpdate", "Go on after a restart", "Threads that an update or a restart cut off", scoped = true),
                Spec.Switch("keepAwakeWhileAgentsWork", "Stay awake while agents work", "Closing a laptop still puts it to sleep"),
            ),
        ),
        SpecGroup(
            "Feedback",
            listOf(
                Spec.Pick(
                    "agentFeedback.mode", "T3 Code feedback", "Agents can report what does not work in T3 Code. Reports go to the T3 team",
                    listOf(Option("off", "Off"), Option("on-request", "When I ask", "You see a short report and send it if you approve"), Option("auto", "Automatic", "Agents also report T3 Code problems they hit on their own")), capability = "agentFeedback",
                ),
            ),
        ),
    )

    /** What T3's mobile app has no switch for, on a machine's own page: who may come in. */
    val access = listOf(
        SpecGroup(
            "Who may come in",
            listOf(
                Spec.Switch("requireConnectDeviceApproval", "Approve new devices", "A device of your account asks before it can use T3 Connect"),
                Spec.Switch("enablePreviewTunnel", "Previews on the phone", "Pages that run on this machine can be opened here"),
            ),
        ),
    )

    private val labs = listOf(
        SpecGroup(
            "Beta",
            listOf(
                Spec.Switch("threadGroupsEnabled", "Thread groups", "Related threads stay together in the list. Long-press a thread, then More, to add it to a group", capability = "threadGroups"),
                Spec.Switch("linkedEnvironmentsEnabled", "Linked machines", "Agents here may work on your other machines, and theirs here", capability = "peerLinks"),
                Spec.Switch("workflowsEnabled", "Workflows", "Runs of several agents by a script", capability = "workflows"),
                Spec.Switch("fastWorktreeCheckout", "Fast worktrees", "On a Mac: cloned from a kept checkout", capability = "fastWorktreeCheckout"),
                Spec.Switch("deleteOldToolCalls", "Delete old tool calls", "Permanently, with the reasoning: when a subagent is idle for 2 days or another thread for 30. Long tool input and output from before a compaction goes after 2 days. Messages and answers stay. Only when the database is over 1 GiB", capability = "deleteOldToolCalls"),
                // T3 has no capability for these two: a machine that has them says them among its settings.
                Spec.Switch("backgroundCompactionEnabled", "Background compaction", "A long conversation is made smaller ahead of time, so the agent does not stop for it", capability = "backgroundCompactionEnabled"),
                Spec.Switch("mcpGatewayEnabled", "MCP gateway", "T3 Code handles the sign-in to MCP servers at an address. Sign in again here if you signed in elsewhere. Changes apply when the agent restarts", capability = "mcpGatewayEnabled"),
                Spec.Switch("guestSharingEnabled", "Guest links", "Threads can be shared with somebody else"),
            ),
        ),
    )
}
