package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.words
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.review.ChangesState
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ChangeFolderTest {
    @Test
    fun `a thread known before its project asks for no diff until the folder is known`(@TempDir dir: Path) {
        Rig(dir.toFile()).bring().use { rig ->
            rig.until("online") { rig.machine.isOnline && rig.played.shellSink != null }
            val asked = CopyOnWriteArrayList<String>()
            val calls = object : MachineCalls by rig.backend.calls("env") {
                override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer {
                    if (method != "review.getDiffPreview") return Answer.None
                    val cwd = payload.words("cwd")
                    asked += cwd
                    return if (cwd.isEmpty()) Answer.None else Answer.Given(MachineCalls.NOTHING)
                }

                override fun follow(method: String, payload: JsonObject, again: Boolean) = emptyFlow<Told>()
            }
            // The thread screen under Changes keeps its subscription during Retry.
            val open = rig.onSync { rig.machine.hub.watch("t") { _, _ -> } }
            LiveChanges(rig.backend, ThreadKey("env", "t"), ChangesPart.Uncommitted, calls = calls).use { changes ->
                changes.load()
                rig.until("watching") { "t" in rig.played.threads }
                rig.played.thread("t", PlayedMachine.window("t"), PlayedMachine.SYNCED)
                rig.until("retry available") { changes.state.value is ChangesState.Failed }
                assertEquals(0, asked.size, "a diff must have a project folder")

                rig.played.shell(PlayedMachine.snapshot(PlayedMachine.row("t")), PlayedMachine.SYNCED)
                rig.until("project") { rig.backend.projectPath("env", "p") == "/x/reef" }
                changes.load()
                rig.until("loaded") { changes.state.value is ChangesState.Here }
                assertEquals(listOf("/x/reef"), asked)
                // The turn count stays the same when the thread moves to its worktree.
                val inTree = PlayedMachine.window("t", sequence = 6).replace(
                    """"projectId":"p"""", """"projectId":"p","worktreePath":"/x/worktree"""",
                )
                rig.played.thread("t", inTree)
                rig.until("new folder") { asked.size >= 2 }
                assertEquals(listOf("/x/reef", "/x/worktree"), asked)
            }
            rig.onSync { open.close() }
        }
    }
}
