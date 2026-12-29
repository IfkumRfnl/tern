package dev.terncode.testing.net

import dev.terncode.testing.outbox.Refusal

/**
 * What T3's server at 58a4e59 says when `orchestration.dispatchCommand` fails, and what each says about the command. Paths are
 * under `.t3ref/apps/server/src`, `O` is `orchestration-v2/Orchestrator.ts`. The same list in prose is
 * `core/testing/evidence/T-0104c/refusals.md`.
 *
 * On the wire the error is an `OrchestrationV2DispatchCommandError` whose `cause.name` is the tag of what was thrown
 * (`ws.ts:2104-2113`; recorded in fixtures/frames/exits.jsonl), or an `EnvironmentAuthorizationError` itself (`ws.ts:2105`).
 * Only the direct cause counts: what is wrapped in an `OrchestratorDispatchError` may come after the commit (`O:16969-17009`),
 * and the text may repeat anything.
 */
object T3Refusals {
    /** [isItself]: the error on the wire, not its cause. */
    class Known(val tag: String, val kind: Refusal, val source: String, val isItself: Boolean = false)

    /**
     * Decided before `commitCommand` (`O:16917`), and not by a follow-up after it: every follow-up is wrapped. The tags with a
     * star are those that T3 itself treats so ("These failures precede commitCommand", `ThreadMessageIntake.ts:21-43`).
     */
    val BEFORE_ANYTHING = listOf(
        Known("EnvironmentAuthorizationError", Refusal.BeforeAnything, "auth/RpcAuthorization.ts:375-381, before the handler; ThreadMessageIntake.ts:121, before dispatch", isItself = true),
        before("ServerRuntimeStartupError", "serverRuntimeStartup.ts:113-133: the gate fails instead of the command"),
        before("AttachmentClaimError", "orchestration-v2/ThreadMessageIntake.ts:247 (and 149): files are claimed before dispatch; what follows it ignores errors (AttachmentClaims.ts:45-63)"),
        before("ThreadManagementProviderInstanceDisabledError", "* orchestration-v2/ThreadManagementService.ts:655-676, 794-852: asked before the orchestrator, and before the receipt"),
        before("OrchestratorProjectionError", "* O:16768, O:17020 and while planning; ThreadManagementService.ts:807-816 before the receipt; every later one is wrapped (O:1786-1798)"),
        before("OrchestratorThreadAlreadyExistsError", "* O:4182-4188, planning thread.create"),
        before("OrchestratorCommandRejectedError", "* O:6556 (a steer of more than 120,000 characters) and O:16861, planning"),
        before("OrchestratorProviderAdapterError", "* O:8774, 9218, 9257 (message.dispatch), O:14560 (run.interrupt), planning"),
        before("OrchestratorSubagentThreadReadOnlyError", "* O:7407, planning a message or an answer"),
        before("OrchestratorThreadAboveModeLimitError", "* O:16769, before planning; O:6198"),
        before("OrchestratorRuntimeModeAboveCeilingError", "* O:16792 and O:16818-16836, after planning, no receipt is written"),
        before("OrchestratorProviderSelectionBusyError", "* O:4939, planning (not one of our commands today)"),
        before("OrchestratorCommandIdConflictError", "* O:16700, O:16964: the id has a receipt for another thread"),
        before("ThreadManagementWorktreeRestoreError", "* ThreadManagementService.ts:966, only sendToThread, which no RPC of ours reaches"),
    )

    /** The receipt of this command says rejected. */
    val PREVIOUSLY_REJECTED = listOf(
        Known("OrchestratorCommandPreviouslyRejectedError", Refusal.PreviouslyRejected, "O:16690-16695 (the receipt was there), O:16954-16959 (it came first)"),
    )

    /** Everything else, also what nobody knows yet. */
    val AMBIGUOUS = listOf(
        Known("OrchestratorDispatchError", Refusal.Ambiguous, "O:16746-16754 (receipt not found: busy), O:16839-16856, O:16930-16938 (commit failed), O:16969-17009 (after the commit)"),
        Known("OrchestratorDomainEventStreamError", Refusal.Ambiguous, "never from a dispatch; not in T3's list"),
        Known("ThreadManagementDurableRunProjectionError", Refusal.Ambiguous, "ThreadManagementService.ts:343: \"was accepted ... without a durable run projection\""),
        Known("EventSinkWriteError", Refusal.Ambiguous, "orchestration-v2/EventSink.ts:1249-1259, if it ever came through unwrapped"),
        Known("SomethingNobodyKnowsYet", Refusal.Ambiguous, "a later server"),
    )

    val ALL = BEFORE_ANYTHING + PREVIOUSLY_REJECTED + AMBIGUOUS

    private fun before(tag: String, source: String) = Known(tag, Refusal.BeforeAnything, source)

    /** The `exit` of a request that failed with [known], as the server writes it. */
    fun exit(known: Known, message: String = "Something about it."): String =
        if (known.isItself) fail("""{"_tag":"${known.tag}","message":"$message","requiredScope":"orchestration:operate"}""") else fail(error(cause(known.tag, message), message))

    fun fail(error: String) = """{"_tag":"Failure","cause":[{"_tag":"Fail","error":$error}]}"""

    fun error(cause: String?, message: String = "Something about it.") =
        """{"_tag":"OrchestrationV2DispatchCommandError","commandId":"cmd-1","commandType":"message.dispatch","message":"$message","detail":"$message"${cause?.let { ""","cause":$it""" }.orEmpty()}}"""

    fun cause(name: String, message: String, inner: String? = null) = """{"name":"$name","message":"$message"${inner?.let { ""","cause":$it""" }.orEmpty()}}"""
}
