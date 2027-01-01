package dev.terncode.live

import dev.terncode.feature.inbox.model.ThreadKey

/** What the last new thread is called and where it is, until its machine says so itself: its screen is there before that. Any thread. */
internal object NewTitles {
    private class Named(val key: ThreadKey, val title: String, val project: String)

    @Volatile
    private var last: Named? = null

    fun put(key: ThreadKey, title: String, project: String) {
        last = Named(key, title, project)
    }

    fun title(key: ThreadKey): String? = last?.takeIf { it.key == key }?.title

    fun project(key: ThreadKey): String? = last?.takeIf { it.key == key }?.project
}
