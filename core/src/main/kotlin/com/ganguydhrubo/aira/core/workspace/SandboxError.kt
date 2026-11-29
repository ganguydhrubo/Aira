package com.ganguydhrubo.aira.core.workspace

/** A known error the sandbox implementation reports to the tool layer; [code] becomes the error of the tool result as is (such as sandbox_network_isolation_unavailable). */
class SandboxError(val code: String, message: String, val recoverable: Boolean = false) : Exception(message)
