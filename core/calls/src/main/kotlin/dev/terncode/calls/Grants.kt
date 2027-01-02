// Ported from T3 Code packages/contracts/src/auth.ts (sessionGrantsScope, legacyParents, mcpClientScopes),
// packages/contracts/src/clientRpcPermissions.ts (CLIENT_GUARDED_RPC_SCOPES, clientRpcRequiredScopes) and
// packages/client-runtime/src/state/commandPermissions.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.calls

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * What this phone's session on a machine may do, as `/api/auth/session` says it (T3 `AuthSessionState`). A limited pairing
 * has fewer; what it may not do is hidden, and is not sent. The server still decides every request.
 */
class Grants private constructor(
    /** The session was read. Until then a guarded command is neither shown nor sent (T3 `permissionAtom`). */
    val known: Boolean,
    private val authenticated: Boolean,
    private val scopes: Set<String>?,
    private val permissions: Set<String>?,
    private val serverUpdateScope: String?,
    private val everything: Boolean = false,
) {
    /** T3 `sessionGrantsScope`. */
    fun grants(scope: String): Boolean {
        if (everything) return true
        if (!known || !authenticated) return false
        if (permissions != null) return scope in permissions
        if (scopes?.contains(scope) == true) return true
        if (serverUpdateScope != null) return false
        val parent = LEGACY_PARENTS[scope]
        return parent != null && scopes?.contains(parent) == true
    }

    /**
     * T3 `sessionHasLegacyPermissions`: a machine that tells the finer permissions apart, and a pairing from before them. It has
     * none of what was split off, so some actions are gone until the phone is paired again.
     */
    val isLegacy: Boolean
        get() = known && authenticated && permissions != null && permissions.all { it in LEGACY_SCOPES } && LEGACY_PARENTS.values.any { it in permissions }

    /** The first scope [method] needs and this session lacks; null when it may. */
    fun missing(method: String, payload: JsonElement? = null): String? = required(method, payload).firstOrNull { !grants(it) }

    /** T3 `permissionAtom`: whether to show [method] at all. */
    fun may(method: String, payload: JsonElement? = null): Boolean = missing(method, payload) == null

    companion object {
        /** No session to go by: fakes, tests, and features that have no machine. */
        val ALL = Grants(true, true, null, null, null, everything = true)

        /** Not read yet: guarded commands wait for it. */
        val UNKNOWN = Grants(false, false, null, null, null)

        /** `/api/auth/session` as it came. */
        fun of(session: JsonElement?): Grants {
            val o = session as? JsonObject ?: return UNKNOWN
            return Grants(
                known = true,
                authenticated = o.flag("authenticated"),
                scopes = (o["scopes"] as? JsonArray)?.let { o.texts("scopes").toSet() },
                permissions = (o["permissions"] as? JsonArray)?.let { o.texts("permissions").toSet() },
                serverUpdateScope = o.at("auth").text("serverUpdateScope"),
            )
        }

        /** T3 `clientRpcRequiredScopes`. */
        fun required(method: String, payload: JsonElement? = null): List<String> {
            when (method) {
                "git.preparePullRequestThread" -> if (payload.text("mode") == "worktree" && payload.text("threadId") != null) return listOf(SOURCE_CONTROL_WRITE, OPERATE)
                "git.runStackedAction" -> if (payload.text("threadId") != null && payload.text("action") in setOf("create_pr", "commit_push_pr")) return listOf(SOURCE_CONTROL_WRITE, READ)
                // Handing out access takes holding it: the caller gets back a credential it can spend itself.
                "peerLinks.pairLink" -> if (payload != null) return listOf(ACCESS_WRITE) + mcpClientScopes(payload.text("access"))
                "guestShare.create" -> return listOf(ACCESS_WRITE, READ)
                "server.checkSecretSource" -> return listOf(SETTINGS_WRITE, PROVIDERS_MANAGE)
            }
            return GUARDED[method]?.let(::listOf).orEmpty()
        }

        private fun mcpClientScopes(access: String?): List<String> = when (access) {
            "read-only" -> listOf(READ)
            "full-access" -> listOf(READ, OPERATE, SETTINGS_WRITE, SOURCE_CONTROL_WRITE)
            else -> listOf(READ, OPERATE)
        }

        private const val READ = "orchestration:read"
        private const val OPERATE = "orchestration:operate"
        private const val SETTINGS_WRITE = "settings:write"
        private const val PROVIDERS_MANAGE = "providers:manage"
        private const val MAINTAIN = "environment:maintain"
        private const val PREVIEW = "preview:operate"
        private const val TERMINAL_OPERATE = "terminal:operate"
        private const val SOURCE_CONTROL_WRITE = "source-control:write"
        private const val ACCESS_WRITE = "access:write"

        /** Client-only fallback for old servers: a scope that came out of a broader one. */
        private val LEGACY_PARENTS = mapOf(
            "filesystem:read" to READ,
            "diagnostics:read" to READ,
            SETTINGS_WRITE to OPERATE,
            PROVIDERS_MANAGE to OPERATE,
            MAINTAIN to OPERATE,
            PREVIEW to OPERATE,
            SOURCE_CONTROL_WRITE to OPERATE,
            "filesystem:write" to OPERATE,
            "terminal:read" to TERMINAL_OPERATE,
        )

        private val LEGACY_SCOPES = setOf(READ, OPERATE, TERMINAL_OPERATE, "review:write", "access:read", ACCESS_WRITE, "relay:read", "relay:write")

        private val GUARDED: Map<String, String> = buildMap {
            for (m in listOf("provider.auth.removeMethod", "provider.mcpSignIn.start", "mcpGateway.signIn.start", "mcpGateway.signIn.complete", "mcpGateway.signOut", "provider.mcpSignIn.complete")) put(m, PROVIDERS_MANAGE)
            put("preview.close", PREVIEW)
            put("preview.stopLocalServer", TERMINAL_OPERATE)
            for (m in listOf("server.runStorageCleanup", "server.checkOtlpEndpoint", "server.checkSecretSource", "server.listTextGeneratorModels", "issueTrackers.connect", "issueTrackers.bindProject",
                "sourceControl.signInStart", "sourceControl.signInWait", "sourceControl.signInCancel")) put(m, SETTINGS_WRITE)
            put("server.reclaimDatabaseSpace", MAINTAIN)
            put("server.refreshProviders", READ)
            for (m in listOf("runAction", "update", "comment", "updateComment", "submitReview", "replyToThread", "setThreadResolution", "setReaction", "setFilesViewed", "requestReviewers", "setLabels")) put("pullRequests.$m", SOURCE_CONTROL_WRITE)
            for (m in listOf("create", "comment", "update", "setState", "react")) put("issues.$m", SOURCE_CONTROL_WRITE)
            for (m in listOf("sourceControl.cloneRepository", "sourceControl.publishRepository", "sourceControl.star", "projectClone.start", "projectClone.cancel", "projectClone.retry", "vcs.pull",
                "git.runStackedAction", "git.preparePullRequestThread", "vcs.createWorktree", "vcs.removeWorktree", "workspace.addTaskFolderRepository", "vcs.createRef", "vcs.switchRef", "vcs.init")) put(m, SOURCE_CONTROL_WRITE)
            for (m in listOf("workspace.approveLayoutCommands", "workflows.saveDefinition", "workflows.deleteDefinition")) put(m, TERMINAL_OPERATE)
            for (m in listOf("pullRequests.generateReviewGuide", "projects.createFromThread", "threads.moveWorkspace", "server.prepareTriage", "scheduledTasks.upsert", "scheduledTasks.setEnabled",
                "scheduledTasks.delete", "scheduledTasks.runNow", "scheduledTasks.rotateWebhookToken", "orchestration.stopWorkflow", "workflows.answer", "workflows.resume", "workflows.cancel",
                "orchestration.forceStopThread", "threadHandoff.start", "threadHandoff.cancel", "threadHandoff.adopt", "captains.moveLinkedThread", "agentFeedback.answerRequest", "secrets.storePasted", "homeWidgets.delete", "homeWidgets.applyEdits")) put(m, OPERATE)
            for (m in listOf("guestShare.create", "peerLinks.link", "peerLinks.unlink", "peerLinks.answerRequest", "peerLinks.pairClient", "peerLinks.pairLink")) put(m, ACCESS_WRITE)
        }
    }
}

/** What [MachineCalls.grants] is where no session is read. */
internal val ALL_GRANTS: StateFlow<Grants> = MutableStateFlow(Grants.ALL)
