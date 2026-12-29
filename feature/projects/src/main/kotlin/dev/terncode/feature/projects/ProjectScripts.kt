// After T3 Code packages/shared/src/projectScripts.ts (resolveProjectScripts) at 678a906e. MIT, see NOTICE.
package dev.terncode.feature.projects

import dev.terncode.calls.flag
import dev.terncode.calls.get
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * The scripts a project runs, as the machine's [settings] decide: the project's own override, else the machine's defaults
 * once settings are folded, else the older per-project override (null there means the defaults), else the project's
 * scripts, else the defaults. [settings] null: the project's scripts.
 */
fun resolveScripts(settings: JsonElement?, projectId: String, own: List<JsonElement>): List<Script> {
    val s = settings as? JsonObject ?: return own.map { Script.of(it) }
    val defaults = (s["defaultProjectScripts"] as? JsonArray).orEmpty()
    val chosen: List<JsonElement> = (s["projectSettingsOverrides"]?.get(projectId)?.get("defaultProjectScripts") as? JsonArray)
        ?: if (s.flag("projectSettingsFolded")) defaults
        else {
            val legacy = (s["projectScriptOverrides"] as? JsonObject)?.get(projectId)
            when {
                legacy is JsonNull -> defaults
                legacy is JsonArray -> legacy
                else -> own.ifEmpty { defaults }
            }
        }
    return chosen.filterIsInstance<JsonObject>().map { Script.of(it) }
}
