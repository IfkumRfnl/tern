package dev.terncode.sync

import dev.terncode.sync.thread.ThreadInput

/** Synthetic stream values for tests that need a thread of a certain size rather than T3's answer. */
object Synthetic {
    const val THREAD = "thread-1"

    const val TIME = "2026-06-20T00:00:00.000Z"

    fun item(
        n: Int, text: String = "Text $n", status: String = "completed", type: String = "assistant_message", extra: String = "", at: String = TIME, ordinal: Int = n, message: String = "message-$n",
    ): String =
        """{"id":"item-$n","threadId":"$THREAD","runId":"run-1","nodeId":null,"providerThreadId":null,"providerTurnId":null,"nativeItemRef":null,"parentItemId":null,""" +
            """"ordinal":$ordinal,"status":"$status","title":null,"startedAt":null,"completedAt":null,"updatedAt":"$at","type":"$type",""" +
            """"messageId":"$message","text":"$text","streaming":false$extra}"""

    fun message(n: Int, text: String = "Text $n"): String =
        """{"createdBy":"agent","creationSource":"provider","id":"message-$n","threadId":"$THREAD","runId":"run-1","nodeId":null,"role":"assistant","text":"$text",""" +
            """"attachments":[],"streaming":true,"createdAt":"2026-06-20T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"}"""

    fun run(id: String = "run-1", status: String = "running", ordinal: Int = 1, message: String = "u", completed: String? = null) =
        """{"id":"$id","threadId":"$THREAD","ordinal":$ordinal,"providerInstanceId":"p","modelSelection":{"instanceId":"p","model":"m"},"userMessageId":"$message","status":"$status",""" +
            """"requestedAt":"$TIME","startedAt":"$TIME","completedAt":${completed?.let { "\"$it\"" }}}"""

    fun thread(title: String = "Title", rollback: String? = null) =
        """{"id":"$THREAD","projectId":"project-1","title":"$title","updatedAt":"$TIME"${rollback?.let { ",\"rollbackRequestId\":\"$it\"" }.orEmpty()}}"""

    fun snapshot(
        sequence: Long = 100,
        items: Int = 3,
        runs: String = run(),
        more: String = "",
        history: String = "",
        thread: String = thread(),
        itemOf: (Int) -> String = { item(it) },
    ): String {
        val all = (1..items).map(itemOf)
        val rows = all.mapIndexed { i, item -> """{"position":$i,"visibility":"local","sourceThreadId":"$THREAD","sourceItemId":"item-${i + 1}","item":$item}""" }
        return """{"kind":"snapshot","snapshotSequence":$sequence,"projection":{"thread":$thread,"runs":[$runs],"messages":[${(1..items).joinToString(",") { message(it) }}],""" +
            """"turnItems":[${all.joinToString(",")}],"visibleTurnItems":[${rows.joinToString(",")}]$more,"updatedAt":"2026-06-20T00:00:00.000Z"}$history}"""
    }

    fun event(sequence: Long, type: String, payload: String): String =
        """{"kind":"event","sequence":$sequence,"event":{"id":"e$sequence","threadId":"$THREAD","occurredAt":"2026-06-20T00:00:01.000Z","type":"$type","payload":$payload}}"""

    const val SYNCHRONIZED = """{"kind":"synchronized"}"""

    fun StreamSink<ThreadInput>.send(vararg values: String) = received(values.map(ThreadInput::decode))
}
