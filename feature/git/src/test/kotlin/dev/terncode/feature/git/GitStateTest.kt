package dev.terncode.feature.git

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GitStateTest {
    private fun after(before: GitStatus?, json: String) = GitStatus.after(before, Json.parseToJsonElement(json))!!

    private val local = """{"isRepo":true,"hasPrimaryRemote":true,"isDefaultRef":false,"refName":"t3/x","hasWorkingTreeChanges":true,"workingTree":{"files":[{"path":"a/b.kt","insertions":3,"deletions":1}],"insertions":3,"deletions":1},"sourceControlProvider":{"kind":"gitlab"}}"""

    @Test
    fun `events of one part keep the other`() {
        val one = after(null, """{"_tag":"snapshot","local":$local,"remote":null}""")
        assertEquals(GitAction.CommitPushPull, one.next)
        assertEquals("Commit, push and create MR", one.label(one.next!!))
        val two = after(one, """{"_tag":"remoteUpdated","remote":{"hasUpstream":true,"aheadCount":2,"behindCount":1,"pr":{"number":7,"title":"T","url":"u","baseRef":"main","headRef":"x","state":"open"}}}""")
        assertEquals("1 file changed · 2 ahead · 1 behind · MR #7 open", two.summary)
        assertEquals(GitAction.Commit, two.next)
        val clean = local.replace("\"hasWorkingTreeChanges\":true", "\"hasWorkingTreeChanges\":false")
        val three = after(two, """{"_tag":"localUpdated","local":$clean}""")
        assertNull(three.next) // ahead and behind
        assertEquals("Behind the remote: pull first", three.whyNoPush)
        assertEquals(GitAction.Pull, three.copy(ahead = 0).next)
        assertEquals(GitAction.Push, three.copy(behind = 0).next)
        assertEquals(GitAction.CreatePull, three.copy(behind = 0, pull = null).next)
        assertEquals(GitAction.Push, three.copy(behind = 0, pull = null, isDefault = true).next)
        assertNull(three.copy(behind = 0, hasUpstream = false, hasPrimaryRemote = false).next)
        // An upstream alone is nowhere to push to.
        assertNull(three.copy(behind = 0, hasPrimaryRemote = false).next)
        assertEquals("Detached HEAD", three.copy(branch = null).title)
    }

    @Test
    fun `a branch is found by words with spaces and without accents`() {
        assertEquals("feature-login", branchQuery(" feature  login "))
        assertTrue(branchMatches("feature/Łódź-login", "lodz-login"))
        assertTrue(branchMatches("한글", "하"))
        assertFalse(branchMatches("main", "mine"))
    }

    @Test
    fun `names of branches`() {
        assertEquals("feature/my-new-thing", branchName(" My new  thing! "))
        assertEquals("fix/a_b", branchName("fix/a_b"))
        assertEquals("", branchName(" !! "))
        assertEquals("feature/update-3", freeName(setOf("feature/update", "feature/update-2")))
    }
}
