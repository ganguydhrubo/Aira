package com.ganguydhrubo.aira.mcp.ui

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.ganguydhrubo.aira.settings.ui.models.use

/**
 * A brand logo: some paths in a 24x24 viewport (`d` is the old single-path form), the shape colour, and the fill rule.
 * [tile] is a brand colour that is too bright: then it is used as the background and the shape is dark; when empty the default light background is used.
 */
@Serializable
data class McpLogoData(
    val color: String,
    val tile: String? = null,
    val paths: List<String> = emptyList(),
    val d: String = "",
    val evenOdd: Boolean = false,
) {
    val allPaths: List<String> get() = (paths + d).filter { it.isNotBlank() }
}

@Serializable
private data class McpLogosDto(val formatVersion: Int, val logos: Map<String, McpLogoData>)

/**
 * Brand logo assets: parse `assets/mcp/mcp-logos.json` and lazily load each brand's path + official brand colour into
 * a self-tinted [ImageVector] (no image loading library is brought in). When `logo(id)` finds nothing it returns null, and the caller falls back to the category icon.
 */
class McpLogos private constructor(private val logos: Map<String, McpLogoData>) {
    private val cache = mutableMapOf<String, ImageVector?>()

    /** The background colour when there is a brand mark (the brand's own bright background, otherwise the default light background); null when there is no brand mark. */
    fun tile(id: String): Color? {
        val data = logos[id] ?: return null
        return data.tile?.let(::parseColor) ?: DefaultTile
    }

    fun logo(id: String): ImageVector? {
        val data = logos[id] ?: return null
        return cache.getOrPut(id) { runCatching { vector(data) }.getOrNull() }
    }

    private fun vector(data: McpLogoData): ImageVector =
        ImageVector.Builder(
            defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = 24f, viewportHeight = 24f,
        ).apply {
            val fill = SolidColor(parseColor(data.color))
            val rule = if (data.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero
            data.allPaths.forEach { d ->
                addPath(pathData = PathParser().parsePathString(d).toNodes(), fill = fill, pathFillType = rule)
            }
        }.build()

    companion object {
        const val ASSET_PATH = "mcp/mcp-logos.json"
        private val json = Json { ignoreUnknownKeys = true }
        private val hex = Regex("^#?[0-9A-Fa-f]{6}$")

        /** The default background of a brand mark: a fixed light colour in both modes, so a dark brand mark is readable in dark mode too (the generator computes contrast against it). */
        val DefaultTile = Color(0xFFF4F4F5)

        /** Lenient parsing: a wholly broken file returns empty; a single entry with no path or an invalid color is skipped. */
        fun parse(text: String): McpLogos = try {
            val dto = json.decodeFromString<McpLogosDto>(text)
            McpLogos(dto.logos.filterValues { it.allPaths.isNotEmpty() && hex.matches(it.color) && (it.tile == null || hex.matches(it.tile)) })
        } catch (e: Exception) {
            McpLogos(emptyMap())
        }

        fun load(context: Context): McpLogos = try {
            parse(context.assets.open(ASSET_PATH).use { it.readBytes().toString(Charsets.UTF_8) })
        } catch (e: Exception) {
            McpLogos(emptyMap())
        }

        private fun parseColor(c: String): Color = Color(0xFF000000L or c.removePrefix("#").toLong(16))
    }
}
