// After T3 Code apps/mobile/src/native/HighlightedCodeBlock.tsx (FENCE_DISPLAY_NAMES) at 9ba287906 and the names of
// react-native-enriched-markdown's CodeBlockLanguages.cpp (pingdotgg/enriched-markdown cc403e2); both MIT, see NOTICE.
package dev.terncode.feature.thread.model

/** What the head of a code block calls its language: the official app's name for a fence, or the fence with a capital. */
internal object CodeLabels {
    private val NAMES = mapOf(
        "c++" to "C++", "cc" to "C++", "cpp" to "C++", "cxx" to "C++",
        "cs" to "C#", "csharp" to "C#",
        "css" to "CSS",
        "golang" to "Go",
        "graphql" to "GraphQL",
        "html" to "HTML",
        "javascript" to "JavaScript", "js" to "JavaScript",
        "json" to "JSON", "jsonc" to "JSON", "jsonl" to "JSONL",
        "jsx" to "JSX",
        "kt" to "Kotlin", "kts" to "Kotlin",
        "md" to "Markdown",
        "objc" to "Objective-C", "objectivec" to "Objective-C",
        "php" to "PHP",
        "powershell" to "PowerShell", "ps1" to "PowerShell",
        "py" to "Python",
        "rb" to "Ruby",
        "rs" to "Rust",
        "scss" to "SCSS",
        "sh" to "Shell",
        "sql" to "SQL",
        "toml" to "TOML",
        "ts" to "TypeScript", "typescript" to "TypeScript",
        "tsx" to "TSX",
        "xml" to "XML",
        "yaml" to "YAML", "yml" to "YAML",
    )

    fun of(fence: String): String {
        val lower = fence.lowercase()
        return NAMES[lower] ?: lower.replaceFirstChar { it.uppercaseChar() }
    }
}
