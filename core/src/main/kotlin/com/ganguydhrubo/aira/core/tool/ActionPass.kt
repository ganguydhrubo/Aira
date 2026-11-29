package com.ganguydhrubo.aira.core.tool

/**
 * The credential for executing a tool that changes the outside world: [ToolDispatcher.execute] needs it. The constructor is internal, so the App module cannot build one;
 * in core only the execution entry (core.action.ActionExecutor) builds it, guarded by SingleEntryTest. Read-only calls go through [ToolDispatcher.executeRead].
 */
class ActionPass internal constructor()
