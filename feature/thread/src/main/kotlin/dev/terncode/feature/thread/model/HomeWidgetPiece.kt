// Which answers show the "Add to Home Screen" card follows T3 Code at c03c95b24 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val SETS_WIDGET = "t3_widget_set"
private const val MARK = "t3-home-widget/"

/** An agent made or changed a widget for the home screen: its card is drawn by the app, out of the machine's own list. */
internal fun homeWidgetOf(tool: String, data: JsonObject): PageRef? {
    val id = (if (tool.endsWith(SETS_WIDGET)) (data["widget"] as? JsonObject)?.get("id") else null) ?: data["homeWidgetId"]
    val text = (id as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return null
    return PageRef(MARK + text, "Home screen widget", 160, emptyList())
}

/** Set for the card of a widget, which is no page. */
val PageRef.homeWidgetId: String? get() = attachmentId.takeIf { it.startsWith(MARK) }?.substring(MARK.length)
