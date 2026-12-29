package dev.terncode.benchmark.s4

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

/** 5,000 mixed rows (PLAN.md 2.2 row 20). */
@RunWith(AndroidJUnit4::class)
class S4TimelineBenchmark : S4Bench() {
    @Test fun plain() = scroll("timeline", "plain")
    @Test fun blocks() = scroll("timeline", "blocks")
    @Test fun canvas() = scroll("timeline", "canvas")
    @Test fun canvasAll() = scroll("timeline", "canvas-all")
    @Test fun rec() = scroll("timeline", "rec")
    @Test fun recAll() = scroll("timeline", "rec-all")
}

/** One 2,000-line code block. */
@RunWith(AndroidJUnit4::class)
class S4CodeBenchmark : S4Bench() {
    @Test fun composeWhole() = scroll("code", "compose-whole")
    @Test fun composeChunks() = scroll("code", "compose-chunks")
    @Test fun canvasChunks() = scroll("code", "canvas-chunks")
    @Test fun recChunks() = scroll("code", "rec-chunks")
}

/** One message growing to 50 KB at 20 Hz (PLAN.md 2.2 rows 15 and 16). */
@RunWith(AndroidJUnit4::class)
class S4StreamBenchmark : S4Bench() {
    @Test fun fullWhole() = stream("full-whole")
    @Test fun tailWhole() = stream("tail-whole")
    @Test fun fullBlock() = stream("full-block")
    @Test fun tailBlock() = stream("tail-block")
    @Test fun tailCanvas() = stream("tail-canvas")
    @Test fun tailDirect() = stream("tail-direct")
}
