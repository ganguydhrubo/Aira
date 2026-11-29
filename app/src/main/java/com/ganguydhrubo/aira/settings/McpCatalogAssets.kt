package com.ganguydhrubo.aira.settings

import android.content.Context
import com.ganguydhrubo.aira.core.cap.mcp.McpCatalog
import com.ganguydhrubo.aira.core.cap.mcp.McpCatalogParser

/**
 * The MCP server catalog bundled with the app: reads `assets/mcp/catalog.json`, with lenient parsing (a single broken entry is skipped and does not block the others).
 * The catalog holds only declarative presets without secrets; secrets are entered by the user at connect time and delivered through encrypted storage.
 */
object McpCatalogAssets {
    const val ASSET_PATH = "mcp/catalog.json"

    /** UI languages the catalog text must cover; service-specific names are not translated. */
    val REQUIRED_LOCALES: List<String> = listOf("en", "ar", "fa", "ja", "ko", "es", "pt", "ru", "id", "tr")

    fun load(context: Context): McpCatalog = parse(
        context.assets.open(ASSET_PATH).use { it.readBytes().toString(Charsets.UTF_8) },
    )

    /** Lenient parsing; a single bad preset is skipped, and catalog-level errors are thrown as usual. */
    fun parse(text: String): McpCatalog = McpCatalogParser.parseLenient(text)
}
