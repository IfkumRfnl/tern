package dev.terncode.design.icons

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Theme

/** Whose model it is, in the stroke of the app's own icons. [ink]: in its own colour, where a colour is meant. */
@Immutable
class Brand internal constructor(val shape: IconShape, val filled: Boolean = false, val ink: (Theme) -> Color = { it.text.primary })

/** The marks name their owners and nothing else; they are redrawn for this app's grid. */
@Suppress("ktlint", "MaxLineLength")
object Brands {
    /** Eleven rays of uneven length. */
    val Claude = Brand(IconShape("M11.96 10.80L11.69 3.01M12.70 11.03L16.67 5.51M13.07 11.46L20.23 7.89M13.18 12.23L19.65 13.51M12.93 12.75L18.85 17.53M12.28 13.17L13.90 19.98M11.70 13.16L9.72 20.91M11.05 12.74L5.77 16.85M10.82 12.21L3.24 13.57M10.94 11.45L4.82 8.25M11.32 11.01L7.10 4.93", stroke = 2.3f), ink = { if (it.dark) Color(0xFFD97757) else Color(0xFFC15F3C) })

    /** After "brand-openai" of Tabler Icons (MIT, see NOTICE). */
    val OpenAi = Brand(
        IconShape(
            "M11.217 19.384a3.501 3.501 0 0 0 6.783-1.217v-5.167l-6-3.35M5.214 15.014a3.501 3.501 0 0 0 4.446 5.266l4.34-2.534v-6.946" +
                "M6 7.63c-1.391-.236-2.787.395-3.534 1.689a3.474 3.474 0 0 0 1.271 4.745l4.263 2.514 6-3.348M12.783 4.616a3.501 3.501 0 0 0-6.783 1.217v5.067l6 3.45" +
                "M18.786 8.986a3.501 3.501 0 0 0-4.446-5.266l-4.34 2.534v6.946M18 16.302c1.391.236 2.787-.395 3.534-1.689a3.474 3.474 0 0 0-1.271-4.745l-4.308-2.514-5.955 3.42",
            stroke = 1.7f,
        ),
    )
    /** Antigravity's arch, in one colour: T3 reaches Gemini through it and shows it so. */
    val Antigravity = Brand(
        IconShape("M12 2.8c5.3 0 4.6 8.9 9 14.9 1.2 1.6.1 3.2-1.6 2.3-3.7-2-3.9-7-7.4-7s-3.7 5-7.4 7c-1.7.9-2.8-.7-1.6-2.3 4.4-6 3.7-14.9 9-14.9Z", stroke = 0.8f),
        filled = true, ink = { if (it.dark) Color(0xFF4F93FF) else Color(0xFF2F6FE4) },
    )
    val Cursor = Brand(IconShape("M12 3.4l7.6 4.3v8.6L12 20.6l-7.6-4.3V7.7ZM4.6 7.8 12 12l7.4-4.2M12 12v8.4"))
    val Xai = Brand(IconShape("M4.8 4.8 19 19.4M19.2 4.6l-6.4 7M9.6 15 5 20", stroke = 2.1f))
    val OpenCode = Brand(IconShape("M6 4h12v16H6ZM9.6 8h4.8v8H9.6Z", stroke = 1.9f))
    val Other = Brand(Icons.LocalModel, ink = { it.text.secondary })

    private val FAMILIES = listOf(
        Regex("claude|opus|sonnet|haiku|fable") to Claude,
        Regex("gpt|codex|(^|[^a-z])o[1-9]($|[^a-z])") to OpenAi,
        Regex("gemini") to Antigravity,
        Regex("grok") to Xai,
    )

    /** By the model first: a kind of agent can offer several makers' models. [driver] is T3's word for the kind of agent. */
    fun of(driver: String, model: String = ""): Brand {
        val name = model.lowercase()
        if (name.isNotEmpty()) FAMILIES.firstOrNull { it.first.containsMatchIn(name) }?.let { return it.second }
        return when {
            driver.startsWith("claude") -> Claude
            driver.startsWith("codex") || driver == "openai" -> OpenAi
            driver.startsWith("gemini") || driver.startsWith("antigravity") -> Antigravity
            driver.startsWith("cursor") -> Cursor
            driver.startsWith("grok") || driver.startsWith("xai") -> Xai
            driver.startsWith("opencode") -> OpenCode
            else -> Other
        }
    }

    val all: List<Brand> get() = listOf(Claude, OpenAi, Antigravity, Cursor, Xai, OpenCode, Other)
}

@Composable
fun BrandIcon(theme: Theme, brand: Brand, modifier: Modifier = Modifier, size: Dp = 18.dp) = Icon(brand.shape, brand.ink(theme), modifier, size, filled = brand.filled)

/** In another drawing, in its quiet colour. */
fun DrawScope.drawBrand(brand: Brand, color: Color, topLeft: Offset, size: Dp) = drawIcon(brand.shape, color, topLeft, size, filled = brand.filled)
