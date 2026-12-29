// What T3's server says when a command fails: apps/server/src at 58a4e59 (MIT, see NOTICE), read for docs/decisions/011.2. The same
// list with every place in prose is core/testing/evidence/T-0104c/refusals.md; RefusalWireSuite asks for each on the wire.
package dev.terncode.net

import dev.terncode.sync.outbox.RefusalKind
import kotlinx.serialization.json.JsonObject

/**
 * What a refusal of `orchestration.dispatchCommand` says about the command. Only an error that T3 decides before anything is
 * written, or its receipt of a rejection, says that it was not done; and only if it is the direct cause: what is wrapped
 * in an `OrchestratorDispatchError` can come after the commit (Orchestrator.ts:16969-17009), and a text can repeat anything.
 * Whatever is not named here is ambiguous, also what a later server says.
 */
internal object Refusals {
    /** Before the handler (auth/RpcAuthorization.ts:375-381, ThreadMessageIntake.ts:121): the error itself, not a cause. */
    private const val AUTHORIZATION = "EnvironmentAuthorizationError"

    /** Every other error is the cause in one of these (ws.ts:2104-2113). */
    private const val DISPATCH = "OrchestrationV2DispatchCommandError"

    /** There is a receipt for this command, and it says rejected (Orchestrator.ts:16690-16695, 16954-16959). */
    private const val PREVIOUSLY = "OrchestratorCommandPreviouslyRejectedError"

    /** Those from ThreadMessageIntake.ts:21-43 are T3's own list: "These failures precede commitCommand". */
    private val BEFORE_ANYTHING = setOf(
        "ServerRuntimeStartupError", // serverRuntimeStartup.ts:113-133
        "AttachmentClaimError", // ThreadMessageIntake.ts:247 and 149
        "ThreadManagementProviderInstanceDisabledError", // ThreadManagementService.ts:655-676; T3's list
        "OrchestratorProjectionError", // Orchestrator.ts:16768, 17020, while planning; T3's list
        "OrchestratorThreadAlreadyExistsError", // Orchestrator.ts:4182-4188; T3's list
        "OrchestratorCommandRejectedError", // Orchestrator.ts:6556, 16861; T3's list
        "OrchestratorProviderAdapterError", // Orchestrator.ts:8774, 9218, 9257, 14560; T3's list
        "OrchestratorSubagentThreadReadOnlyError", // Orchestrator.ts:7407; T3's list
        "OrchestratorThreadAboveModeLimitError", // Orchestrator.ts:6198, 16769; T3's list
        "OrchestratorRuntimeModeAboveCeilingError", // Orchestrator.ts:16792, 16818-16836; T3's list
        "OrchestratorProviderSelectionBusyError", // Orchestrator.ts:4939; T3's list
        "OrchestratorCommandIdConflictError", // Orchestrator.ts:16700, 16964; T3's list
        "ThreadManagementWorktreeRestoreError", // ThreadManagementService.ts:966; T3's list
    )

    /** [error]: what the request failed with, and it failed with this alone. */
    fun kind(error: JsonObject): RefusalKind {
        val tag = error.text("_tag")
        if (tag == AUTHORIZATION) return RefusalKind.BeforeAnything
        if (tag != DISPATCH) return RefusalKind.Ambiguous
        val cause = (error["cause"] as? JsonObject)?.text("name")
        return when (cause) {
            null -> RefusalKind.Ambiguous
            PREVIOUSLY -> RefusalKind.PreviouslyRejected
            in BEFORE_ANYTHING -> RefusalKind.BeforeAnything
            else -> RefusalKind.Ambiguous
        }
    }
}
