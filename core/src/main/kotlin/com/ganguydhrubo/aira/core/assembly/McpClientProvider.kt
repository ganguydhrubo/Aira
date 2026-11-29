package com.ganguydhrubo.aira.core.assembly

import com.ganguydhrubo.aira.core.cap.mcp.McpCapability
import com.ganguydhrubo.aira.core.cap.mcp.McpConnection
import com.ganguydhrubo.aira.core.cap.mcp.mcpAssemblyReason
import com.ganguydhrubo.aira.core.capability.Capability
import com.ganguydhrubo.aira.core.capability.CapabilityStatus
import com.ganguydhrubo.aira.core.capability.PromptEnv
import com.ganguydhrubo.aira.core.run.RunSpec
import com.ganguydhrubo.aira.core.tool.AgentTool

internal class McpClientProvider(private val connection: McpConnection) : CapabilityProvider {
    override val id: String = "mcp:${connection.endpoint.serverId}"
    override fun open(spec: RunSpec): Capability = try {
        McpCapability(connection, id)
    } catch (e: Exception) {
        McpFailedCapability(id, connection.endpoint.serverId, mcpAssemblyReason(e))
    }
}

/** If the catalogue or a capability fails to build, only that server is dropped; the error stays in the hint so it does not drag down other capabilities. */
private class McpFailedCapability(
    override val id: String,
    private val serverId: String,
    private val reason: String,
) : Capability {
    override fun status() = CapabilityStatus.Unavailable("MCP server '$serverId' could not be assembled: $reason")
    override fun tools(): List<AgentTool> = emptyList()
    override fun sections(env: PromptEnv): List<String> = listOf(
        "MCP server '$serverId' could not be assembled: $reason. Its tools are unavailable; other capabilities remain available.",
    )
}
