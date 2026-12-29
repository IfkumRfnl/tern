package dev.terncode.nav

import java.net.URLDecoder
import java.net.URLEncoder

/** Everything the one back stack can hold. */
sealed interface Destination {
    data object Inbox : Destination
    data class Thread(val environmentId: String, val threadId: String) : Destination
    data class NewThread(val environmentId: String? = null, val projectId: String? = null) : Destination
    data class Changes(val environmentId: String, val threadId: String) : Destination
    data object Usage : Destination
    data object Settings : Destination
    data object Pairing : Destination
    data object Account : Destination

    /** A screen of a lazy feature, by the feature's name. */
    data class At(val feature: String, val args: List<String> = emptyList()) : Destination {
        constructor(feature: Enum<*>, vararg args: String) : this(feature.name, args.toList())

        operator fun get(i: Int): String = args.getOrElse(i) { "" }
    }

    /** One line, for the saved state of the activity. */
    fun encode(): String = when (this) {
        Inbox -> "inbox"
        is Thread -> "thread/${enc(environmentId)}/${enc(threadId)}"
        is NewThread -> if (environmentId == null || projectId == null) "new" else "new/${enc(environmentId)}/${enc(projectId)}"
        is Changes -> "changes/${enc(environmentId)}/${enc(threadId)}"
        Usage -> "usage"
        Settings -> "settings"
        Pairing -> "pairing"
        Account -> "account"
        is At -> (listOf("at", feature) + args).joinToString("/") { enc(it) }
    }

    companion object {
        /** Null for what this version does not know. */
        fun decode(line: String): Destination? {
            val parts = line.split('/').map { URLDecoder.decode(it, "UTF-8") }
            return when (parts[0]) {
                "inbox" -> Inbox
                "thread" -> if (parts.size == 3) Thread(parts[1], parts[2]) else null
                "new" -> if (parts.size == 3) NewThread(parts[1], parts[2]) else NewThread()
                "changes" -> if (parts.size == 3) Changes(parts[1], parts[2]) else null
                "usage" -> Usage
                "settings" -> Settings
                "pairing" -> Pairing
                "account" -> Account
                "at" -> if (parts.size > 1) At(parts[1], parts.drop(2)) else null
                else -> null
            }
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}
