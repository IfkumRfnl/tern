// "Your permissions" follows T3 Code apps/mobile/src/features/settings/EnvironmentRoutesSection.tsx and
// packages/shared/src/authScopeOptions.ts (AUTH_SCOPE_OPTIONS, sessionPermissionsUnavailableMessage) at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.terncode.calls.Grants
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.PageWords
import dev.terncode.design.tokens.Theme

/** T3's scopes in its order, with its names. */
private val SCOPES = listOf(
    "orchestration:read" to "View environment",
    "orchestration:operate" to "Operate tasks",
    "settings:write" to "Change environment settings",
    "providers:manage" to "Manage providers",
    "environment:maintain" to "Maintain environment",
    "preview:operate" to "Control previews",
    "diagnostics:read" to "View diagnostics and usage",
    "terminal:read" to "View terminals",
    "terminal:operate" to "Use terminals",
    "source-control:write" to "Change source control",
    "filesystem:read" to "Read files",
    "filesystem:write" to "Write files",
    "access:read" to "View access",
    "access:write" to "Manage access",
    "relay:read" to "View relay",
    "relay:write" to "Manage relay",
    "relay:configure" to "Configure relay (admin)",
)

/** What this phone's session on the machine may do, for the way in use; folded until asked. */
@Composable
internal fun Permissions(theme: Theme, online: Boolean, grants: Grants) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        SettingRow(theme, "Your permissions", "", true, onClick = { open = !open }) { Icon(if (open) Icons.ChevronDown else Icons.ChevronRight, theme.text.tertiary) }
        if (!open) return@Column
        when {
            !online -> PageWords(theme, "Connect to this environment to view this session’s permissions.")
            !grants.known -> PageWords(theme, "Checking permissions…")
            else -> {
                PageWords(theme, "Applies to the way marked In use. Other ways may have different permissions and have not been checked.")
                for ((scope, title) in SCOPES) PageWords(theme, "$title: ${if (grants.grants(scope)) "Allowed" else "Not granted"}")
            }
        }
    }
}
