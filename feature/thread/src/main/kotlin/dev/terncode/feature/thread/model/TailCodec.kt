package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.markdown.Align
import dev.terncode.markdown.CodeKind
import dev.terncode.markdown.Target
import dev.terncode.markdown.TargetKind
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * The end of a timeline as it was drawn last (PLAN.md 2.5, `thread_tail`): the last entries with their finished blocks, so
 * the first frame parses nothing. Binary, big-endian: version, entries; an entry is its key, kind, texts and blocks; a
 * block its type, key part, room, card and content. Strings are a length and UTF-8 bytes. What cannot be read is no cache.
 *
 * Raise [VERSION] with every change of the format or of what a block means.
 */
internal object TailCodec {
    const val VERSION = 19
    const val ENTRIES = 40

    /** Older entries go first when the tail would be larger. At least one screen is kept in any case. */
    const val BYTES = 192 * 1024
    private const val LEAST = 4

    fun encode(list: RenderList, sequence: Long): StoredTail {
        val parts = ArrayList<ByteArray>()
        var size = 0
        for (e in list.entries.asReversed()) {
            if (parts.size == ENTRIES) break
            // Its lines belong to this phone's own sending, which is read anew.
            if (e.kind == EntryKind.Status) continue
            val bytes = ByteArrayOutputStream().also { TailWriter(DataOutputStream(it)).entry(e) }.toByteArray()
            if (parts.size >= LEAST && size + bytes.size > BYTES) break
            size += bytes.size
            parts += bytes
        }
        val out = ByteArrayOutputStream(size + 8)
        DataOutputStream(out).run {
            writeInt(parts.size)
            for (p in parts.asReversed()) write(p)
        }
        return StoredTail(sequence, VERSION, out.toByteArray(), null)
    }

    /** Null for another version and for anything damaged. */
    fun decode(tail: StoredTail): RenderList? {
        if (tail.codecVersion != VERSION) return null
        return try {
            val reader = TailReader(DataInputStream(ByteArrayInputStream(tail.payload)), tail.payload.size)
            RenderList(List(reader.count()) { reader.entry() }).takeIf { list -> hasNoTwins(list) }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun hasNoTwins(list: RenderList): Boolean {
        val keys = HashSet<BlockKey>()
        return list.entries.all { e -> e.blocks.all { keys.add(it.key) } }
    }
}

private enum class Kind { Text, Rule, Code, Table, Picture, Attachments, Acts, Work, Note, Answers, Unsupported, Page, Fold, More, Agent, Viewed, Handoff, Sender }

private class TailWriter(private val out: DataOutputStream) {
    fun entry(e: Entry) {
        string(e.key)
        out.writeByte(e.kind.ordinal)
        out.writeBoolean(e.text != null)
        e.text?.let {
            string(it.messageId)
            string(it.text)
            out.writeBoolean(it.isUser)
            out.writeBoolean(it.forks)
        }
        // Steps are read with the thread; a closed line is what stands there until then.
        val blocks = e.blocks.filter { it !is StepBlock && it !is DetailBlock && it !is StatusBlock && it !is WorkflowBlock }
        out.writeInt(blocks.size)
        for (b in blocks) block(b)
    }

    private fun head(kind: Kind, b: RBlock) {
        out.writeByte(kind.ordinal)
        out.writeLong(b.key.part)
        out.writeFloat(b.top)
        out.writeByte(b.card.ordinal)
    }

    private fun block(b: RBlock) {
        if (b is DetailsBlock) return block(b.head) // Its line, closed; what it holds comes with the thread.
        when (b) {
            is TextBlock -> {
                head(Kind.Text, b)
                out.writeByte(b.role.ordinal)
                out.writeByte(b.level)
                text(b.text)
                nest(b.nest)
            }
            is RuleBlock -> {
                head(Kind.Rule, b)
                nest(b.nest)
            }
            is CodeBlock -> code(b)
            is TableBlock -> table(b)
            is PictureBlock -> {
                head(Kind.Picture, b)
                target(b.target)
                string(b.alt)
                nest(b.nest)
            }
            else -> line(b)
        }
    }

    private fun line(b: RBlock) {
        when (b) {
            is AttachmentsBlock -> {
                head(Kind.Attachments, b)
                list(b.files) {
                    string(it.id)
                    string(it.name)
                    out.writeBoolean(it.image)
                    string(it.sent.orEmpty())
                }
            }
            is ActsBlock -> {
                head(Kind.Acts, b)
                string(b.messageId)
                string(b.time)
                out.writeBoolean(b.user)
                out.writeBoolean(b.plan)
                string(b.switched)
                string(b.badge)
                out.writeBoolean(b.forks)
            }
            is FoldBlock -> {
                head(Kind.Fold, b)
                string(b.label)
                out.writeInt(b.work.steps)
                out.writeInt(b.work.files)
                out.writeLong(b.work.ms)
                out.writeLong(b.since)
                out.writeInt(b.agents?.active ?: 0)
                out.writeInt(b.agents?.total ?: 0)
            }
            is MoreBlock -> {
                head(Kind.More, b)
                out.writeBoolean(b.open)
            }
            is SenderBlock -> {
                head(Kind.Sender, b)
                string(b.name)
                string(b.line)
                out.writeBoolean(b.sender != null)
                b.sender?.let { s -> listOf(s.threadId, s.environmentId.orEmpty(), s.title.orEmpty()).forEach(::string) }
            }
            is WorkBlock -> work(b)
            is NoteBlock -> {
                head(Kind.Note, b)
                out.writeByte(b.mark.ordinal)
                text(b.text)
                out.writeBoolean(b.bad)
                string(b.title)
                out.writeBoolean(b.divides)
            }
            is HandoffBlock -> {
                head(Kind.Handoff, b)
                list(b.ends.from + b.ends.to) {
                    string(it.instance)
                    string(it.model)
                }
                out.writeBoolean(b.bad)
            }
            is AnswersBlock -> {
                head(Kind.Answers, b)
                list(b.all) { a ->
                    string(a.question)
                    string(a.text)
                    list(a.files) {
                        string(it.id)
                        string(it.name)
                        out.writeBoolean(it.image)
                    }
                }
            }
            is ViewedBlock -> {
                head(Kind.Viewed, b)
                list(b.pictures) {
                    string(it.id)
                    string(it.name)
                    out.writeBoolean(it.image)
                }
            }
            is UnsupportedBlock -> {
                head(Kind.Unsupported, b)
                string(b.name)
            }
            is AgentBlock -> {
                head(Kind.Agent, b)
                val c = b.agent
                string(c.title)
                string(c.status)
                out.writeByte(c.tone.ordinal)
                for (s in listOf(c.runsOn, c.took, c.model, c.detail, c.link)) {
                    out.writeBoolean(s != null)
                    if (s != null) string(s)
                }
                string(c.driver)
                string(c.modelId)
                out.writeLong(c.since)
                string(c.instance)
                string(c.runsIn)
            }
            is PageBlock -> {
                head(Kind.Page, b)
                string(b.page.attachmentId)
                string(b.page.title)
                out.writeInt(b.page.height)
                list(b.page.heights) {
                    out.writeInt(it.first)
                    out.writeInt(it.second)
                }
                out.writeBoolean(b.page.app != null)
                b.page.app?.let { a -> listOf(a.itemId, a.server, a.tool, a.uri, a.csp, a.permissions).forEach(::string) }
            }
            else -> error("not kept: $b")
        }
    }

    private fun code(b: CodeBlock) {
        head(Kind.Code, b)
        out.writeByte(b.info.kind.ordinal)
        string(b.info.language)
        string(b.info.label)
        string(b.info.path)
        out.writeInt(b.lines)
        list(b.code.chunks) { string(it) }
        nest(b.nest)
        out.writeBoolean(b.complete)
    }

    private fun table(b: TableBlock) {
        head(Kind.Table, b)
        list(b.aligns) { out.writeByte(it.ordinal) }
        list(b.head) { text(it) }
        list(b.rows) { row -> list(row) { text(it) } }
        // Usually the very same rows.
        out.writeBoolean(b.sample === b.rows)
        if (b.sample !== b.rows) list(b.sample) { row -> list(row) { text(it) } }
        out.writeByte(b.ends.ordinal)
        nest(b.nest)
    }

    private fun work(b: WorkBlock) {
        head(Kind.Work, b)
        out.writeInt(b.work.steps)
        out.writeInt(b.work.files)
        out.writeLong(b.work.ms)
        out.writeBoolean(b.work.running != null)
        b.work.running?.let {
            string(it.text)
            out.writeBoolean(it.command)
        }
        string(b.work.said)
        out.writeBoolean(b.work.failed)
        val (kind, one, two) = when (val icon = b.work.icon) {
            null -> Triple(0, "", "")
            is ToolIcon.Inline -> Triple(1, icon.light, icon.dark)
            is ToolIcon.App -> Triple(2, icon.id, icon.name)
            is ToolIcon.Server -> Triple(3, icon.name, "")
        }
        out.writeByte(kind)
        string(one)
        string(two)
    }

    private fun text(t: RText) {
        string(t.text)
        out.writeInt(t.runs.size)
        for (n in t.runs) out.writeInt(n)
        list(t.targets.asList()) { target(it) }
    }

    private fun target(t: Target) {
        out.writeByte(t.kind.ordinal)
        string(t.href)
        string(t.title.orEmpty())
        out.writeBoolean(t.link != null)
        t.link?.let { target(it) }
    }

    private fun nest(n: Nest) {
        out.writeInt(n.levels.size)
        for (l in n.levels) out.writeLong(l)
    }

    private inline fun <T> list(all: List<T>, write: (T) -> Unit) {
        out.writeInt(all.size)
        for (one in all) write(one)
    }

    private fun string(s: String) {
        val bytes = s.encodeToByteArray()
        out.writeInt(bytes.size)
        out.write(bytes)
    }
}

/** [limit] is the size of the whole: no count in it can be larger, whatever it says. */
private class TailReader(private val input: DataInputStream, private val limit: Int) {
    fun count(): Int = input.readInt().also { if (it < 0 || it > limit) throw IOException("a count of $it") }

    fun entry(): Entry {
        val key = string()
        val kind = one(EntryKind.entries)
        val text = if (input.readBoolean()) EntryText(string(), string(), input.readBoolean(), input.readBoolean()) else null
        return Entry(key, kind, List(count()) { block(key) }, text)
    }

    private fun block(entry: String): RBlock {
        val kind = one(Kind.entries)
        val key = BlockKey(entry, input.readLong())
        val top = input.readFloat()
        val card = one(CardPart.entries)
        return when (kind) {
            Kind.Text -> {
                val role = one(TextRole.entries)
                val level = input.readUnsignedByte()
                TextBlock(key, top, role, text(), nest(), card, level)
            }
            Kind.Rule -> RuleBlock(key, top, nest(), card)
            Kind.Code -> code(key, top, card)
            Kind.Table -> table(key, top)
            Kind.Picture -> PictureBlock(key, top, target(0), string(), nest(), card)
            Kind.Attachments -> AttachmentsBlock(key, top, List(count()) { AttachmentMark(string(), string(), input.readBoolean(), string().ifEmpty { null }) }, card)
            Kind.Acts -> ActsBlock(key, top, string(), string(), input.readBoolean(), input.readBoolean(), string(), string(), forks = input.readBoolean())
            Kind.Fold -> FoldBlock(key, top, string(), WorkSummary(input.readInt(), input.readInt(), input.readLong()), open = false, since = input.readLong(), agents = AgentCount(input.readInt(), input.readInt()).takeIf { it.total > 0 })
            Kind.More -> MoreBlock(key, top, input.readBoolean(), card)
            Kind.Sender -> SenderBlock(key, top, string(), string(), if (input.readBoolean()) SenderMark(string(), string().ifEmpty { null }, string().ifEmpty { null }) else null, open = false, card = card)
            Kind.Work -> WorkBlock(key, top, work(), open = false)
            Kind.Note -> NoteBlock(key, top, one(NoteMark.entries), text(), input.readBoolean(), string(), input.readBoolean())
            Kind.Handoff -> {
                val ends = List(count()) { HandoffEnd(string(), string()) }
                if (ends.isEmpty()) throw IOException("a handoff to nobody")
                HandoffBlock(key, top, Handoff(ends.dropLast(1), ends.last()), input.readBoolean())
            }
            Kind.Answers -> AnswersBlock(key, top, List(count()) { Answered(string(), string(), List(count()) { AttachmentMark(string(), string(), input.readBoolean()) }) })
            Kind.Unsupported -> UnsupportedBlock(key, top, string())
            Kind.Viewed -> ViewedBlock(key, top, List(count()) { AttachmentMark(string(), string(), input.readBoolean()) })
            Kind.Agent -> {
                val title = string()
                val status = string()
                val tone = one(AgentTone.entries)
                fun maybe() = if (input.readBoolean()) string() else null
                AgentBlock(key, top, AgentCard(title, status, tone, maybe(), maybe(), maybe(), maybe(), maybe(), string(), string(), input.readLong(), instance = string(), runsIn = string()))
            }
            Kind.Page -> PageBlock(key, top, PageRef(string(), string(), input.readInt(), List(count()) { input.readInt() to input.readInt() }, if (input.readBoolean()) AppRef(string(), string(), string(), string(), string(), string()) else null))
        }
    }

    private fun code(key: BlockKey, top: Float, card: CardPart): CodeBlock {
        val info = CodeInfo(one(CodeKind.entries), string(), string(), string())
        val lines = input.readInt()
        val chunks = List(count()) { string() }
        if (chunks.isEmpty()) throw IOException("code without a chunk")
        return CodeBlock(key, top, info, lines, CodeText(chunks), nest(), input.readBoolean(), card)
    }

    private fun table(key: BlockKey, top: Float): TableBlock {
        val aligns = List(count()) { one(Align.entries) }
        val head = List(count()) { text() }
        val rows = List(count()) { List(count()) { text() } }
        val sample = if (input.readBoolean()) rows else List(count()) { List(count()) { text() } }
        if (head.size != aligns.size || (rows + sample).any { it.size != head.size }) throw IOException("a table that is not one")
        return TableBlock(key, top, aligns, head, rows, sample, one(CardPart.entries), nest())
    }

    private fun work(): WorkSummary {
        val steps = input.readInt()
        val files = input.readInt()
        val ms = input.readLong()
        val running = if (input.readBoolean()) StepLine(string(), input.readBoolean()) else null
        return WorkSummary(steps, files, ms, running, string(), input.readBoolean(), icon())
    }

    private fun icon(): ToolIcon? {
        val kind = input.readUnsignedByte()
        val one = string()
        val two = string()
        return when (kind) {
            0 -> null
            1 -> ToolIcon.Inline(one, two)
            2 -> ToolIcon.App(one, two)
            3 -> ToolIcon.Server(one)
            else -> throw IOException("an unknown icon")
        }
    }

    private fun text(): RText {
        val text = string()
        val runs = IntArray(count()) { input.readInt() }
        val targets = Array(count()) { target(0) }
        check(text, runs, targets.size)
        return RText(text, runs, targets)
    }

    private fun check(text: String, runs: IntArray, targets: Int) {
        if (runs.size % RText.STRIDE != 0) throw IOException("half a run")
        var end = 0
        for (i in runs.indices step RText.STRIDE) {
            if (runs[i] <= end || runs[i + 2] >= targets) throw IOException("a run out of place")
            end = runs[i]
        }
        if (end != text.length) throw IOException("runs that do not cover the text")
    }

    private fun target(depth: Int): Target {
        if (depth > MOST_LINKS) throw IOException("links without end")
        val kind = one(TargetKind.entries)
        val href = string()
        val title = string().ifEmpty { null }
        return Target(kind, href, title, if (input.readBoolean()) target(depth + 1) else null)
    }

    private fun nest(): Nest {
        val levels = LongArray(count()) { input.readLong() }
        if (!Nest.isReadable(levels)) throw IOException("a level that is none")
        return if (levels.isEmpty()) Nest.NONE else Nest(levels)
    }

    private fun <T> one(all: List<T>): T = all.getOrNull(input.readUnsignedByte()) ?: throw IOException("an unknown kind")

    private fun string(): String {
        val bytes = ByteArray(count())
        input.readFully(bytes)
        return bytes.decodeToString()
    }

    private companion object {
        const val MOST_LINKS = 4
    }
}
