package dev.terncode.feature.thread.fake

/** The invented texts of design/prototype/src/data.js, so the screens can be laid side by side. */
internal object FakeTexts {
    const val TEST_OUTPUT = """$ ./gradlew :sync:test --console=plain
> Task :sync:compileKotlin
> Task :sync:testClasses
> Task :sync:test

SyncQueueTest
  ✓ keeps order inside one lane              (12 ms)
  ✓ drains lanes independently               (31 ms)
  ✓ resumes after process death              (84 ms)
  ✓ drops nothing on a 503                   (19 ms)

BUILD SUCCESSFUL in 11s
24 actionable tasks: 6 executed, 18 up-to-date"""

    private const val FENCE = "```"

    private const val CODE = """${FENCE}kotlin
internal class LaneQueue(
    private val store: QueueStore,
    private val clock: Clock,
) {
    private val lanes = ConcurrentHashMap<LaneId, Mutex>()

    // One writer per lane. Lanes never wait for each other.
    suspend fun enqueue(op: PendingOp): Ticket =
        lane(op.lane).withLock {
            val seq = store.append(op, at = clock.now())
            Ticket(op.id, seq)
        }

    suspend fun drain(lane: LaneId, send: suspend (PendingOp) -> Ack) {
        while (true) {
            val next = store.head(lane) ?: return
            when (val ack = send(next)) {
                is Ack.Accepted -> store.remove(next.id)
                is Ack.Retry -> delay(ack.after)
                is Ack.Rejected -> store.park(next.id, ack.reason)
            }
        }
    }
}
$FENCE"""

    const val PATCH = """@@ -41,12 +41,15 @@ class SyncWorker
     override suspend fun doWork(): Result {
-        val ops = queue.all()
-        for (op in ops) {
-            val ack = api.send(op)
-            if (!ack.ok) return Result.retry()
-            queue.remove(op)
+        val lanes = queue.lanes()
+        coroutineScope {
+            for (lane in lanes) launch {
+                queue.drain(lane) { op -> api.send(op) }
+            }
         }
+        if (queue.hasParked()) notifier.showParked()
         return Result.success()
     }"""

    const val PLAN = """The queue is one long list today, so a single upload that keeps failing blocks every edit behind it. I split it into **lanes**, one per document.

### What changes

1. Each operation belongs to a lane. Order is kept *inside* a lane and nowhere else.
2. A lane drains on its own coroutine. A `503` in one lane only delays that lane.
3. Rejected operations are parked with a reason instead of being retried forever.

$CODE

The worker becomes short, because `LaneQueue` now owns retries:

${FENCE}diff path=sync/src/main/kotlin/SyncWorker.kt
$PATCH
$FENCE

I measured both versions with 400 queued operations and one endpoint returning errors:

| Case | Before | After | Change |
|---|---:|---:|---:|
| All healthy | 3.8 s | 1.1 s | −71% |
| One lane failing | 61.0 s | 1.2 s | −98% |
| Airplane mode, resume | 4.4 s | 1.3 s | −70% |
| Peak memory | 38 MB | 41 MB | +8% |

Two things you may want to decide later:

- Parked operations have no screen yet. They only raise a notification.
- The old table is still written for one release, so a [rollback](https://example.invalid/rollback) loses nothing."""

    const val ASK = "Uploads block edits when one of them keeps failing. Rework the sync queue so one bad operation can’t hold up everything else. Measure it before and after."

    const val BASELINE = "I have the baseline. One failing upload holds the whole queue for 61 seconds, because the worker stops at the first error. I will give each document its own lane."

    const val BENCH_OUTPUT = "SyncBench.allHealthy      3.8 s\nSyncBench.oneFailing     61.0 s\nSyncBench.resume          4.4 s"

    const val FLAKY_ASK = "The multipart upload test fails about one run in eight on CI. Find out why and fix it, please don’t just add a retry."

    const val FLAKY_OUTPUT = """ ✓ 17 runs passed
 ✗ 3 runs failed

 FAIL  test/upload/multipart.test.ts > assembles parts in order
 AssertionError: expected part 2 to arrive before part 3
   at assemble (src/upload/assemble.ts:38:11)"""

    const val FLAKY_ANSWER = """The test is right and the code is wrong. `assemble()` trusts arrival order, and parts are uploaded in parallel, so part 3 sometimes lands first.

I sort by part number before joining, and reject a gap instead of silently producing a short file:

${FENCE}ts
const ordered = parts.toSorted((a, b) => a.number - b.number);
for (const [i, part] of ordered.entries()) {
  if (part.number !== i + 1) throw new MissingPart(i + 1);
}
return concat(ordered.map((p) => p.body));
$FENCE

I would like to run the upload tests to confirm it."""

    /** Text of at least [bytes] characters in which every kind of block comes up. */
    fun long(bytes: Int): String {
        val out = StringBuilder(bytes + PLAN.length)
        var i = 1
        while (out.length < bytes) out.append("## Part ").append(i++).append("\n\n").append(PLAN).append("\n\n")
        return out.substring(0, bytes)
    }
}
