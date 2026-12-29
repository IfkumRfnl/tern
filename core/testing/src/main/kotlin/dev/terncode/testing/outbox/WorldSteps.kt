package dev.terncode.testing.outbox

/** The stream of [threadId] cannot be had this time. */
fun OutboxWorld.failLookUp(threadId: String) {
    if (!isOpen) return
    transport.wanted -= threadId
    threads.failed(threadId)
    tell("lookUpFailed") { outbox.lookUpFailed(threadId) }
    settle()
}

/** One page of history of a thread that is shown. False: there is none, or the client has asked for five. */
fun OutboxWorld.page(threadId: String): Boolean {
    if (!isOpen || server.isMissing(threadId)) return false
    val facts = threads.page(threadId) ?: return false
    rules.paged(threadId, facts)
    tell("observed") { outbox.observed(threadId, facts) }
    settle()
    return true
}

/** As far back as the client asks. */
fun OutboxWorld.pageAll(threadId: String) {
    var isMore = true
    while (isMore) isMore = page(threadId)
}

/** The look-ups the outbox asked for. */
fun OutboxWorld.serveWanted() = transport.wanted.toList().forEach { synchronize(it) }

fun OutboxWorld.delete(threadId: String) {
    server.gone += threadId
    if (threadId in shown) synchronize(threadId)
}

/** Perfect conditions until nothing changes any more. */
fun OutboxWorld.runClean(all: Collection<String>) {
    crashAt = -1
    fates.clear()
    disk.fails = { false }
    listenerThrows = false
    repeat(CLEAN_STEPS) {
        connect()
        all.filter { it !in shown }.forEach { synchronize(it) }
        if (third) cleanLookUps(all)
        answer()
        stream()
        advance(CLEAN_MILLIS)
    }
    invariants.checkSettled(all)
}

private fun OutboxWorld.cleanLookUps(all: Collection<String>) {
    serveWanted()
    all.forEach { pageAll(it) }
}

private const val CLEAN_STEPS = 100
private const val CLEAN_MILLIS = 2_000L
