package dev.terncode.testing.outbox

/** What the subscriptions of the present socket show, as far back as each one reaches. */
internal class WorldThreads(private val world: OutboxWorld) {
    val shown = HashMap<String, ThreadFacts>()
    private val oldest = HashMap<String, Int>()
    private val pages = HashMap<String, Int>()
    private val missing = HashSet<String>()

    /** Since when every look-up of a thread has failed, on this socket. */
    private val failingSince = HashMap<String, Long>()

    fun forget() {
        shown.clear()
        oldest.clear()
        pages.clear()
        missing.clear()
        failingSince.clear()
    }

    /** A new subscription: the newest rows. */
    fun subscribed(threadId: String): ThreadFacts {
        failingSince.remove(threadId)
        pages.remove(threadId)
        if (world.server.isMissing(threadId)) missing += threadId else missing -= threadId
        val window = world.server.window[threadId]
        oldest[threadId] = if (window == null) 0 else maxOf(0, world.server.count(threadId) - window)
        return show(threadId)
    }

    private fun show(threadId: String): ThreadFacts {
        val reach = oldest[threadId] ?: 0
        return world.server.facts(threadId, if (reach == 0) null else world.server.count(threadId) - reach).also { shown[threadId] = it }
    }

    /** One more page of history; null when there is none, or when the client has asked often enough. */
    fun page(threadId: String): ThreadFacts? {
        val facts = shown[threadId] ?: return null
        val asked = pages[threadId] ?: 0
        if (facts.isComplete || asked >= OutboxWorld.PAGES) return null
        pages[threadId] = asked + 1
        oldest[threadId] = maxOf(0, oldest.getValue(threadId) - world.server.window.getValue(threadId))
        return show(threadId)
    }

    /** It was not there when it was asked for, and now it is. A client asks for such a thread again. */
    fun appeared(): List<String> = missing.filter { !world.server.isMissing(it) }

    /** What a subscription that is still there brings; null when nothing is new. */
    fun news(threadId: String): ThreadFacts? {
        if (threadId in world.server.unreadable || threadId in missing || world.server.isMissing(threadId)) return null
        val before = shown[threadId]
        return show(threadId).takeIf { it != before }
    }

    fun failed(threadId: String) {
        shown.remove(threadId)
        failingSince.getOrPut(threadId) { world.now }
    }

    /** 011.3: the user may go on without knowing. */
    fun cannotBeLookedUp(threadId: String): Boolean {
        if (threadId in world.server.unreadable || world.server.isMissing(threadId)) return true
        return failingSince[threadId]?.let { world.now - it >= OutboxWorld.FAILING } == true
    }
}
