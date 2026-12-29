package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.FakeTexts
import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.model.Timeline
import dev.terncode.feature.thread.view.RowsMoved
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.protocol.model.TimelineRow
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.ZoneOffset
import kotlin.random.Random

/** What the model holds and what an update costs, on the JVM. Nothing here is a millisecond or a megabyte of the phone. */
class MemoryTest {
    private val all = listOf(ViewChange.EVERYTHING)
    private val out = File(System.getProperty("tern.counts")).also { it.parentFile.mkdirs() }

    private fun say(line: String) {
        println(line)
        out.appendText(line + "\n")
    }

    /** The mixture of `:cli gen`'s window: 500 rows, about one mebibyte of text. */
    private fun window(rows: Int): List<TimelineRow> {
        val random = Random(11)
        val source = FakeTexts.long(400_000)
        fun text(n: Int) = random.nextInt(source.length - n).let { source.substring(it, it + n) }
        return (1..rows).map { i ->
            when (random.nextInt(100)) {
                in 0..1 -> Make.user("$i", text(200))
                in 2..27 -> Make.agent("$i", text(if (random.nextInt(10) == 0) 9000 else 3200))
                in 28..39 -> Make.think("$i", text(400))
                in 40..69 -> Make.command("$i", "pnpm test --filter ${random.nextInt(99)}", "exitCode" to 0)
                in 70..83 -> Make.edit("$i", "src/a$i.ts", "@@ -1 +1 @@\n-a\n+b")
                else -> Make.row(Make.item("dynamic_tool", "$i", "toolName" to "Read", "input" to mapOf("file_path" to "src/b$i.ts")))
            }
        }
    }

    private fun used(): Long {
        repeat(4) {
            System.gc()
            Thread.sleep(30)
        }
        return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
    }

    @Test
    fun `what is held for 500 rows`() {
        timeline().apply(TestView(window(50)), all) // classes and tables are not counted
        for (n in intArrayOf(500, 5_000)) {
            val rows = window(n)
            val text = rows.sumOf { r -> (r.item as? dev.terncode.protocol.model.AssistantMessageItem)?.text?.length ?: 0 }
            val before = used()
            val t = timeline()
            var list: RenderList? = t.apply(TestView(rows), all).list
            val held = used() - before
            say("$n rows, ${text / 1024} Ki characters of replies: ${list!!.entries.size} entries, ${list.size} items, ${held / 1024} KiB held beside the rows (${held / n} bytes a row)")
            assertTrue(held < 20_000L * n, "$held")
            list = null
            assertTrue(t.made == n && list == null)
        }
    }

    @Test
    fun `an update costs the same in a short and a long thread`() {
        for (n in intArrayOf(100, 500, 5_000)) {
            val rows = window(n)
            val t = Timeline(ZoneOffset.UTC)
            t.apply(TestView(rows, runs = listOf(Make.run())), all)
            val source = FakeTexts.long(50_000)
            t.apply(TestView(rows + Make.agent("s", "x", true), runs = listOf(Make.run())), listOf(ViewChange(moved = listOf(RowsMoved(n, 0, 1)))))
            val views = (1..400).map { TestView(rows + Make.agent("s", source.take(it * 125), true), runs = listOf(Make.run())) }
            val change = listOf(ViewChange(replaced = intArrayOf(n)))
            val times = LongArray(views.size)
            var fresh = 0
            var last: RenderList? = null
            for ((i, v) in views.withIndex()) {
                val t0 = System.nanoTime()
                val list = t.apply(v, change).list
                times[i] = System.nanoTime() - t0
                last?.let { before -> fresh = maxOf(fresh, newBlocks(before, list)) }
                last = list
            }
            val half = times.copyOfRange(200, 400).also { it.sort() }
            say("$n rows, one reply growing to 50,000 characters: p50 ${half[100] / 1000} us, p95 ${half[190] / 1000} us per update, at most $fresh new blocks")
            assertTrue(fresh <= 4, "$fresh")
        }
    }

    private fun newBlocks(a: RenderList, b: RenderList): Int {
        val old = HashSet<RBlock>(a.size)
        for (i in maxOf(0, a.size - 40) until a.size) old += a[i]
        return (maxOf(0, b.size - 40) until b.size).count { b[it] !in old }
    }
}
