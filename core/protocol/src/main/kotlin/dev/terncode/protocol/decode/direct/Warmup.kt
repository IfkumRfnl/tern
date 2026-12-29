package dev.terncode.protocol.decode.direct

/**
 * Uses the decoder once on synthetic values of every kind, so that the first real thread does not pay for loading and
 * linking its classes. Run it on the decode pool as soon as the inbox is drawn; it touches nothing but the decoder.
 * One round loads everything; more rounds let a JIT see the loops, which a device without a baseline profile needs.
 */
object Warmup {
    private const val BASE = """"threadId":@1,"runId":@2,"nodeId":null,"providerThreadId":null,"providerTurnId":null,"nativeItemRef":{"nativeId":"n"},"parentItemId":null,"ordinal":1,""" +
        """"status":"completed","title":"a \"title\"","startedAt":"2026-01-01T00:00:00.000Z","completedAt":null,"updatedAt":"2026-01-01T00:00:00.000Z""""
    private const val FILE = """{"path":"a","kind":"modified","additions":1,"deletions":2}"""
    private const val MODEL = """{"instanceId":"i","model":"m","options":[{"id":"o","value":"v"}]}"""
    private const val REMOTE = """{"environmentId":"e","threadId":"t","label":"l","title":"t"}"""
    private const val FILES = """"files":[$FILE],"filesTotal":{"count":1,"additions":1,"deletions":2}"""

    /** Type to the members it adds. */
    internal val ITEMS: Map<String, String> = mapOf(
        "user_message" to """"messageId":@0,"text":"line\nline","inputIntent":"turn_start","attachments":[{"id":"a","type":"image","name":"n","mimeType":"m","sizeBytes":1}],"modelSwitch":{"from":$MODEL,"to":$MODEL}""",
        "assistant_message" to """"messageId":@0,"text":"","textOmitted":true,"streaming":false,"phase":"final_answer","attachments":[]""",
        "reasoning" to """"text":"t","streaming":false""",
        "proposed_plan" to """"planId":@0,"markdown":"m","streaming":false""",
        "todo_list" to """"planId":@0,"steps":[{"id":"s","text":"t","status":"running","durationMs":5}]""",
        "user_input_request" to """"requestId":@0,"questions":[{"id":"q","header":"h","question":"q","options":[{"label":"l","description":"d","value":"v"}],"multiSelect":true,"required":false}]""",
        "file_change" to """"fileName":"f","additions":1,"deletions":0,"diffStr":"@@","oldStr":"a","newStr":"b","changes":[{"operation":"o","path":"p"}]""",
        "command_execution" to """"input":"ls","output":"o","exitCode":0,"outputOmitted":false""",
        "file_search" to """"pattern":"p","results":[{"fileName":"f","line":1,"column":2,"preview":"p"}]""",
        "web_search" to """"patterns":["p"],"results":[{"title":"t","url":"u","snippet":"s"}]""",
        "approval_request" to """"requestId":@0,"requestKind":"command","prompt":"p","options":[{"decision":"accept","label":"l"}]""",
        "checkpoint" to """"checkpointId":@0,"scopeId":@0,$FILES""",
        "run_interrupt_request" to """"message":"m"""",
        "run_interrupt_result" to """"message":"m"""",
        "system_notice" to """"message":"m","level":"info"""",
        "error" to """"failure":{"class":"unknown","message":"m","code":null,"retryable":false},"retry":{"attempt":1}""",
        "compaction" to """"driver":null,"summary":"s","beforeTokenCount":9,"afterTokenCount":1""",
        "handoff" to """"contextHandoffId":@0,"fromProviderThreadIds":[@0],"toProviderThreadId":@0,"fromProviderInstanceIds":[@0],"toProviderInstanceId":@0,"fromModelSelections":[$MODEL],"strategy":"s"""",
        "fork" to """"source":{"type":"run"},"targetThreadId":@0""",
        "thread_created" to """"targetThreadId":@0,"targetRunId":@0,"targetModel":"m"""",
        "subagent" to """"subagentId":@0,"origin":"app_owned","driver":"d","providerInstanceId":@0,"childThreadId":@0,"remoteChild":$REMOTE,"prompt":"p","result":null""",
        "dynamic_tool" to """"toolName":"t","input":{"a":[1,{"b":"]"}]},"output":{"ok":true}""",
        "notification" to """"source":{"kind":"subagent"},"outcome":"completed","summary":"s"""",
        "secret_request" to """"label":"l","reason":"r","secretStatus":"pending","fields":[{"name":"n"}]""",
        "link_request" to """"reason":"r","linkStatus":"pending","environmentId":@0""",
        "handoff_request" to """"handoffStatus":"pending","environmentId":@0,"label":"l"""",
        "feedback_request" to """"feedbackStatus":"pending","preview":{"kind":"bug"}""",
    )

    private const val THREAD = """{"id":@1,"projectId":@0,"title":"t","modelSelection":$MODEL,"runtimeMode":"full-access","lineage":{"parentThreadId":null,"rootThreadId":"t","sideChat":false},"tags":["a"],"createdAt":"c","updatedAt":"u"}"""
    private const val RUN = """{"id":@2,"threadId":@1,"ordinal":1,"providerInstanceId":@0,"modelSelection":$MODEL,"userMessageId":@0,"status":"completed","requestedAt":"r","startedAt":"s","completedAt":null}"""

    /** Event type to its record. Ids are written @0, @1, @2: indexes in a snapshot, strings in an event. */
    internal val RECORDS: Map<String, String> = mapOf(
        "thread.metadata-updated" to THREAD,
        "run.updated" to RUN,
        "run-attempt.updated" to """{"id":@0,"runId":@2,"rootNodeId":@0,"status":"completed"}""",
        "node.updated" to """{"id":@0,"runId":@2,"parentNodeId":null,"rootNodeId":@0,"kind":"root_turn","status":"completed"}""",
        "subagent.updated" to """{"id":@0,"threadId":@1,"runId":@2,"parentNodeId":@0,"origin":"app_owned","childThreadId":@0,"remoteChild":$REMOTE,"nativeTaskRef":{"nativeId":"n"},"prompt":"p","modelSelection":$MODEL,"status":"completed","workflow":{"name":"n"},"result":null}""",
        "provider-session.updated" to """{"id":@0,"driver":"d","status":"ready","capabilities":{"sessions":{}},"lastError":null}""",
        "provider-thread.updated" to """{"id":@0,"driver":"d","appThreadId":@1,"status":"idle","firstRunOrdinal":1,"contextUsage":{"usedTokens":1}}""",
        "provider-turn.updated" to """{"id":@0,"providerThreadId":@0,"runAttemptId":@0,"ordinal":1,"status":"completed","tokenUsage":{"usedTokens":1}}""",
        "runtime-request.updated" to """{"id":@0,"nodeId":@0,"kind":"command","status":"pending","responseCapability":{"type":"live"},"createdAt":"c"}""",
        "message.updated" to """{"id":@0,"threadId":@1,"runId":@2,"role":"assistant","text":"a \"quoted\"\nline","attachments":[],"streaming":false,"createdAt":"c","updatedAt":"u"}""",
        "checkpoint-scope.created" to """{"id":@0,"runId":@2,"kind":"root_run","cwd":"/"}""",
        "checkpoint.captured" to """{"id":@0,"scopeId":@0,"runId":@2,"ordinalWithinScope":1,"appRunOrdinal":1,"ref":"r","status":"ready",$FILES}""",
        "context-transfer.updated" to """{"id":@0,"type":"fork","status":"pending","sourceThreadId":@0,"resolution":null}""",
        "thread.visit-recorded" to """{"lastVisitedAt":"v","opens":{"openedAt":1}}""",
        "provider-session.detached" to """{"providerSessionId":"s"}""",
    )

    private val LISTS = mapOf(
        "runs" to "run.updated", "attempts" to "run-attempt.updated", "nodes" to "node.updated", "subagents" to "subagent.updated",
        "providerSessions" to "provider-session.updated", "providerThreads" to "provider-thread.updated", "providerTurns" to "provider-turn.updated",
        "runtimeRequests" to "runtime-request.updated", "messages" to "message.updated", "checkpointScopes" to "checkpoint-scope.created",
        "checkpoints" to "checkpoint.captured", "contextTransfers" to "context-transfer.updated",
    )

    internal fun snapshot(): String {
        val items = ITEMS.map { (type, own) -> """{"id":@0,$BASE,"type":"$type",$own}""" }
        val rows = items.joinToString(",") { """{"position":0,"visibility":"local","sourceThreadId":@1,"sourceItemId":@0,"item":$it}""" }
        val lists = LISTS.map { (name, type) -> "\"$name\":[${RECORDS.getValue(type)}]" }.joinToString(",")
        return ("""{"kind":"snapshot","snapshotSequence":1,"projection":{"thread":$THREAD,$lists,"turnItems":[${items.joinToString(",")}],"visibleTurnItems":[$rows],"updatedAt":"u"},""" +
            """"historyCursor":"c","hasMoreHistory":true,"latestLocalTurnOrdinal":1,"turnItemsOmitLocalVisible":true,"ids":["id","thread","run"]}""").replace("@", "")
    }

    internal fun events(): List<String> {
        val items = ITEMS.map { (type, own) -> "turn-item.updated" to """{"id":@0,$BASE,"type":"$type",$own}""" }
        return (RECORDS.toList() + items).map { (type, record) ->
            val payload = record.replace("@0", "\"id\"").replace("@1", "\"thread\"").replace("@2", "\"run\"")
            """{"kind":"event","sequence":1,"event":{"id":"e","threadId":"t","occurredAt":"o","type":"$type","payload":$payload}}"""
        }
    }

    internal fun shell(): List<String> {
        val thread = """{"id":"t","projectId":"p","title":"t","modelSelection":$MODEL,"runtimeMode":"auto","lineage":null,"status":"idle","pendingRuntimeRequest":{"id":"r","kind":"command","createdAt":"c","blocking":true},"pullRequests":[{"number":1}],"tags":[],"itemCount":1}"""
        val project = """{"id":"p","title":"p","workspaceRoot":"/","repositoryIdentity":{"canonicalKey":"k"},"defaultModelSelection":$MODEL,"scripts":[]}"""
        return listOf(
            """{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":1,"threads":[$thread],"archivedThreads":[],"projects":[$project],"olderSettled":{}}}""",
            """{"kind":"thread.updated","sequence":2,"location":"active","thread":$thread}""", """{"kind":"project.updated","sequence":3,"project":$project}""",
            """{"kind":"thread.removed","sequence":4,"location":"active","threadId":"t"}""", """{"kind":"project.removed","sequence":5,"projectId":"p"}""",
            """{"kind":"synchronized"}""", """{"kind":"snapshot-required"}""",
        )
    }

    fun run(rounds: Int = 1) {
        val snapshot = snapshot()
        val events = events() + """{"kind":"synchronized"}"""
        val shell = shell()
        repeat(rounds) {
            DirectDecoder.threadItem(snapshot)
            events.forEach(DirectDecoder::threadItem)
            shell.forEach(DirectDecoder::shellItem)
        }
    }
}
