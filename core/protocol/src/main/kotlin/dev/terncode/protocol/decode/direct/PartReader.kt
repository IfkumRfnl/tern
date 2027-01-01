package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.model.Attachment
import dev.terncode.protocol.model.CheckpointFile
import dev.terncode.protocol.model.CheckpointFileTotals
import dev.terncode.protocol.model.DeferredWork
import dev.terncode.protocol.model.Failure
import dev.terncode.protocol.model.FileSearchResult
import dev.terncode.protocol.model.Lineage
import dev.terncode.protocol.model.ModelSelection
import dev.terncode.protocol.model.ModelSwitch
import dev.terncode.protocol.model.NativeRef
import dev.terncode.protocol.model.PlanStep
import dev.terncode.protocol.model.Question
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.RemoteChild
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.WebSearchResult

/** Values nested in records. Their ids are always plain strings. */
internal object PartReader {
    fun modelSelection(r: JsonReader): ModelSelection {
        var instance = ""
        var model = ""
        var options: RawJson? = null
        r.members {
            when (it) {
                Keys.INSTANCE_ID -> instance = r.text()
                Keys.MODEL -> model = r.text()
                Keys.OPTIONS -> options = r.rawOrNull()
                else -> r.skip()
            }
        }
        return ModelSelection(instance, model, options)
    }

    fun modelSelectionOrNull(r: JsonReader): ModelSelection? = if (r.isNull()) null else modelSelection(r)

    fun modelSwitch(r: JsonReader): ModelSwitch? {
        if (r.isNull()) return null
        var from = ModelSelection()
        var to = ModelSelection()
        r.members {
            when (it) {
                Keys.FROM -> from = modelSelection(r)
                Keys.TO -> to = modelSelection(r)
                else -> r.skip()
            }
        }
        return ModelSwitch(from, to)
    }

    fun lineage(r: JsonReader): Lineage? {
        if (r.isNull()) return null
        var parent: String? = null
        var relationship: String? = null
        var root: String? = null
        var sideChat = false
        var workflowStep = false
        r.members {
            when (it) {
                Keys.PARENT_THREAD_ID -> parent = r.stringOrNull()
                Keys.RELATIONSHIP_TO_PARENT -> relationship = r.stringOrNull()
                Keys.ROOT_THREAD_ID -> root = r.stringOrNull()
                Keys.SIDE_CHAT -> sideChat = r.boolean()
                Keys.WORKFLOW_STEP -> workflowStep = r.boolean()
                else -> r.skip()
            }
        }
        return Lineage(parent, relationship, root, sideChat, workflowStep)
    }

    fun nativeRef(r: JsonReader): NativeRef? {
        if (r.isNull()) return null
        var id: String? = null
        var strength: String? = null
        var driver: String? = null
        r.members {
            when (it) {
                Keys.NATIVE_ID -> id = r.stringOrNull()
                Keys.STRENGTH -> strength = r.stringOrNull()
                Keys.DRIVER -> driver = r.stringOrNull()
                else -> r.skip()
            }
        }
        return NativeRef(id, strength, driver)
    }

    fun remoteChild(r: JsonReader): RemoteChild? {
        if (r.isNull()) return null
        var environment = ""
        var thread = ""
        var label: String? = null
        var title: String? = null
        r.members {
            when (it) {
                Keys.ENVIRONMENT_ID -> environment = r.text()
                Keys.THREAD_ID -> thread = r.text()
                Keys.LABEL -> label = r.stringOrNull()
                Keys.TITLE -> title = r.stringOrNull()
                else -> r.skip()
            }
        }
        return RemoteChild(environment, thread, label, title)
    }

    fun deferredWork(r: JsonReader): DeferredWork? {
        if (r.isNull()) return null
        var cursor = ""
        var count = 0
        var last = 0L
        r.members {
            when (it) {
                Keys.CURSOR -> cursor = r.text()
                Keys.ITEM_COUNT -> count = r.int()
                Keys.LAST_ORDINAL -> last = r.longOrZero()
                else -> r.skip()
            }
        }
        return DeferredWork(cursor, count, last)
    }

    fun attachment(r: JsonReader): Attachment {
        var id = ""
        var type = ""
        var name: String? = null
        var mime: String? = null
        var size: Long? = null
        var full: Long? = null
        var source: RawJson? = null
        r.members {
            when (it) {
                Keys.ID -> id = r.text()
                Keys.TYPE -> type = r.text()
                Keys.NAME -> name = r.stringOrNull()
                Keys.MIME_TYPE -> mime = r.stringOrNull()
                Keys.SIZE_BYTES -> size = r.longOrNull()
                // A file over the cap of older clients says the cap, and how long it is here (T3 chatAttachment.ts).
                Keys.FULL_SIZE_BYTES -> full = r.longOrNull()
                Keys.SOURCE -> source = r.rawOrNull()
                else -> r.skip()
            }
        }
        return Attachment(id, type, name, mime, full ?: size, source)
    }

    fun planStep(r: JsonReader): PlanStep {
        var id = ""
        var text = ""
        var status = ""
        var anchor: String? = null
        var duration: Long? = null
        r.members {
            when (it) {
                Keys.ID -> id = r.text()
                Keys.TEXT -> text = r.text()
                Keys.STATUS -> status = r.text()
                Keys.DURATION_ANCHOR_AT -> anchor = r.stringOrNull()
                Keys.DURATION_MS -> duration = r.longOrNull()
                else -> r.skip()
            }
        }
        return PlanStep(id, text, status, anchor, duration)
    }

    fun question(r: JsonReader): Question {
        var q = Question("")
        r.members {
            q = when (it) {
                Keys.ID -> q.copy(id = r.text())
                Keys.HEADER -> q.copy(header = r.text())
                Keys.QUESTION -> q.copy(question = r.text())
                Keys.OPTIONS -> q.copy(options = r.list { option(r) })
                Keys.MULTI_SELECT -> q.copy(multiSelect = r.boolean())
                Keys.MIN_SELECTIONS -> q.copy(minSelections = r.longOrNull()?.takeIf { n -> n > 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt())
                Keys.ALLOW_CUSTOM_ANSWER -> q.copy(allowCustomAnswer = r.booleanOrNull())
                Keys.INITIAL_ANSWER -> q.copy(initialAnswer = r.stringOrNull())
                Keys.REQUIRED -> q.copy(required = r.booleanOrNull())
                else -> q.also { r.skip() }
            }
        }
        return q
    }

    private fun option(r: JsonReader): Question.Option {
        var label = ""
        var description = ""
        var value: String? = null
        var preview: String? = null
        r.members {
            when (it) {
                Keys.LABEL -> label = r.text()
                Keys.DESCRIPTION -> description = r.text()
                Keys.VALUE -> value = r.stringOrNull()
                Keys.PREVIEW -> preview = r.stringOrNull()
                else -> r.skip()
            }
        }
        return Question.Option(label, description, value, preview)
    }

    fun fileSearchResult(r: JsonReader): FileSearchResult {
        var file = ""
        var line: Int? = null
        var column: Int? = null
        var preview: String? = null
        r.members {
            when (it) {
                Keys.FILE_NAME -> file = r.text()
                Keys.LINE -> line = r.intOrNull()
                Keys.COLUMN -> column = r.intOrNull()
                Keys.PREVIEW -> preview = r.stringOrNull()
                else -> r.skip()
            }
        }
        return FileSearchResult(file, line, column, preview)
    }

    fun webSearchResult(r: JsonReader): WebSearchResult {
        var title: String? = null
        var url: String? = null
        var snippet: String? = null
        r.members {
            when (it) {
                Keys.TITLE -> title = r.stringOrNull()
                Keys.URL -> url = r.stringOrNull()
                Keys.SNIPPET -> snippet = r.stringOrNull()
                else -> r.skip()
            }
        }
        return WebSearchResult(title, url, snippet)
    }

    fun checkpointFile(r: JsonReader): CheckpointFile {
        var path = ""
        var kind = ""
        var additions = 0
        var deletions = 0
        r.members {
            when (it) {
                Keys.PATH -> path = r.text()
                Keys.KIND -> kind = r.text()
                Keys.ADDITIONS -> additions = r.int()
                Keys.DELETIONS -> deletions = r.int()
                else -> r.skip()
            }
        }
        return CheckpointFile(path, kind, additions, deletions)
    }

    fun fileTotals(r: JsonReader): CheckpointFileTotals? {
        if (r.isNull()) return null
        var count = 0
        var additions = 0
        var deletions = 0
        r.members {
            when (it) {
                Keys.COUNT -> count = r.int()
                Keys.ADDITIONS -> additions = r.int()
                Keys.DELETIONS -> deletions = r.int()
                else -> r.skip()
            }
        }
        return CheckpointFileTotals(count, additions, deletions)
    }

    fun failure(r: JsonReader): Failure {
        var f = Failure()
        r.members {
            f = when (it) {
                Keys.CLASS -> f.copy(kind = r.text())
                Keys.MESSAGE -> f.copy(message = r.text())
                Keys.CODE -> f.copy(code = r.stringOrNull())
                Keys.RETRYABLE -> f.copy(retryable = r.booleanOrNull())
                Keys.RESET_AT -> f.copy(resetAt = r.stringOrNull())
                Keys.VERIFICATION_URL -> f.copy(verificationUrl = r.stringOrNull())
                else -> f.also { r.skip() }
            }
        }
        return f
    }

    fun pendingRequest(r: JsonReader): ShellThread.PendingRequest? {
        if (r.isNull()) return null
        var request = ShellThread.PendingRequest("")
        r.members {
            request = when (it) {
                Keys.ID -> request.copy(id = r.text())
                Keys.KIND -> request.copy(kind = r.text())
                Keys.CREATED_AT -> request.copy(createdAt = r.text())
                Keys.BLOCKING -> request.copy(blocking = r.booleanOrNull())
                Keys.USER_ONLY -> request.copy(userOnly = r.boolean())
                else -> request.also { r.skip() }
            }
        }
        return request
    }
}
