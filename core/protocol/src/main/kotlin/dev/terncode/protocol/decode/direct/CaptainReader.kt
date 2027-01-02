package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.model.Captain

/** T3 `ThreadCaptain` (orchestrationV2.ts at d623a105f): null for none, and for one that does not say since when. */
internal fun captain(r: JsonReader): Captain? {
    if (r.peek() != '{') {
        r.skip()
        return null
    }
    var promotedAt: String? = null
    var status: String? = null
    r.members {
        when (it) {
            Keys.PROMOTED_AT -> promotedAt = r.stringOrNull()
            Keys.STATUS -> status = r.stringOrNull()
            else -> r.skip()
        }
    }
    return promotedAt?.let { Captain(it, status) }
}
