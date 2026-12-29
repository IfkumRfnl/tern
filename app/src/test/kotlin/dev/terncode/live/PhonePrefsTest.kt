package dev.terncode.live

import java.io.File
import java.util.concurrent.Executor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PhonePrefsTest {
    @TempDir
    lateinit var folder: File

    @Test
    fun `what the user set is there after the process has died`() {
        PhonePrefs(folder, Executor(Runnable::run)).change { it.copy(dictates = false, limitsUsed = true, labsSeen = true, steers = false, voice = "m|env") }
        val again = PhonePrefs(folder, Executor(Runnable::run)).also { it.load() }.prefs.value
        assertEquals(listOf(false, true, true, false, "m|env"), listOf(again.dictates, again.limitsUsed, again.labsSeen, again.steers, again.voice))
    }

    @Test
    fun `a crash report says what and where and none of the words`() {
        val told = CrashLog.told(IllegalStateException("private words", RuntimeException("more of them")), "main")
        assertTrue(told.startsWith("java.lang.IllegalStateException\n"), told)
        assertTrue("Caused by java.lang.RuntimeException" in told && "  at dev.terncode.live.PhonePrefsTest" in told, told)
        assertFalse("private" in told || "more of" in told, told)
    }
}
