package com.ganguydhrubo.aira.mcp.ui

/** The layers within the MCP servers page: [List] is this page's home, and the others are the service catalogue, guided connection, service management and the custom server. */
internal enum class McpRoute { List, Catalog, Connect, Manage, Custom }

/**
 * Go back one layer. Both the top bar back button and the system back key follow this table; [List] returns null, meaning going back again leaves this page.
 * [customFrom] is which level the "custom server" was entered from (the list or the catalogue): on going back it returns there, without skipping a level.
 */
internal fun McpRoute.up(customFrom: McpRoute): McpRoute? = when (this) {
    McpRoute.List -> null
    McpRoute.Catalog -> McpRoute.List
    McpRoute.Connect -> McpRoute.Catalog
    McpRoute.Manage -> McpRoute.List
    McpRoute.Custom -> customFrom
}
