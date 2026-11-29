package com.ganguydhrubo.aira.mcp.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Back inside the MCP servers page: each time only one layer back, and the list is where this page is left; a custom server goes back to the level it was entered from. */
class McpRouteTest {
    @Test
    fun backGoesUpOneLevelAtATime() {
        assertNull(McpRoute.List.up(McpRoute.List))
        assertEquals(McpRoute.List, McpRoute.Catalog.up(McpRoute.List))
        assertEquals(McpRoute.Catalog, McpRoute.Connect.up(McpRoute.List))
        assertEquals(McpRoute.List, McpRoute.Manage.up(McpRoute.List))
    }

    @Test
    fun customServerReturnsToWhereItWasOpened() {
        assertEquals(McpRoute.Catalog, McpRoute.Custom.up(McpRoute.Catalog))
        assertEquals(McpRoute.List, McpRoute.Custom.up(McpRoute.List))
        // When created/edited from the service management page, editing is not empty, and the caller passes Manage
        assertEquals(McpRoute.Manage, McpRoute.Custom.up(McpRoute.Manage))
    }
}
