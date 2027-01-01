package dev.terncode.sync

import java.io.File
import java.lang.reflect.Modifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What other modules can call, against api/sync.api. Write it anew with -Dtern.api.write=true and have the lead look at the difference. */
class ApiListingTest {
    @Test
    fun `the public interface is the one that was agreed`() {
        val file = File(checkNotNull(System.getProperty("tern.api")))
        val actual = listing()
        if (System.getProperty("tern.api.write") == "true") file.apply { parentFile.mkdirs() }.writeText(actual)
        assertEquals(file.readText().replace("\r\n", "\n"), actual)
    }

    private fun listing(): String {
        val root = File(EnvironmentSync::class.java.protectionDomain.codeSource.location.toURI())
        val names = if (root.isDirectory) root.walkTopDown().filter { it.extension == "class" }.map { it.relativeTo(root).path.replace('\\', '/') }.toList()
        else java.util.zip.ZipFile(root).use { zip -> zip.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.toList() }
        val metadata = names.map { Class.forName(it.removeSuffix(".class").replace('/', '.')) }
        return metadata.filter(::isPublic).sortedBy { it.name }.joinToString("\n") { type ->
            val members = type.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && !it.isBridge && '$' !in it.name }
                .map { m -> "    ${if (Modifier.isStatic(m.modifiers)) "static " else ""}${m.returnType.typeName} ${m.name}(${m.parameterTypes.joinToString(", ") { it.typeName }})" }
            val constructors = type.declaredConstructors.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map { c -> "    new(${c.parameterTypes.joinToString(", ") { it.typeName }})" }
            (listOf("${if (type.isInterface) "interface" else "class"} ${type.name}") + (constructors + members).sorted()).joinToString("\n")
        } + "\n"
    }

    /** Kotlin's internal classes are public in the bytecode: told apart by their metadata. Their members have a `$module` suffix. */
    private fun isPublic(type: Class<*>): Boolean {
        var at: Class<*>? = type
        while (at != null) {
            if (!Modifier.isPublic(at.modifiers) || at.isAnonymousClass || at.isLocalClass || at.name in INTERNAL) return false
            at = at.declaringClass
        }
        return !type.isSynthetic
    }

    private companion object {
        val INTERNAL = setOf("ChangeLog", "BodyRestore", "BoundedSnapshot", "LocaleOrder", "Timeline", "HistoryMerge", "ThreadCore", "ThreadSaver", "HistoryLoader", "PendingWork", "PullRequestLinks", "TurnItemVisibility", "LookUp", "ThreadKnowledge", "TooMuchHeld", "ThreadInterest", "ThreadReach", "ThreadSearch", "Waiting", "MessageMerge", "HistoryBudget")
            .map { "dev.terncode.sync.thread.$it" }.toSet() + setOf("dev.terncode.sync.shell.ShellReducer", "dev.terncode.sync.shell.ShellCore", "dev.terncode.sync.outbox.OutboxEntry", "dev.terncode.sync.RetryKt", "dev.terncode.sync.RawValuesKt", "dev.terncode.sync.LeftThreads", "dev.terncode.sync.LoggedProblems") +
            setOf("TextsKt", "Elapsed", "Marked", "RouteRace", "Replacement", "EnvironmentSessionPartsKt", "Pulse").map { "dev.terncode.sync.$it" } +
            setOf("OutboxBook", "OutboxLane", "OutboxEnds", "OutboxPump", "OutboxRows", "Moment", "OutboxEntryKt").map { "dev.terncode.sync.outbox.$it" }
    }
}
