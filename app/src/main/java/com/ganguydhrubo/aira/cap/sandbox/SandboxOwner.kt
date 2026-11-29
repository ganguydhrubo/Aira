package com.ganguydhrubo.aira.cap.sandbox

import android.content.Context
import com.ganguydhrubo.aira.core.workspace.SandboxTree

/** The sandbox's state and tree lock in the process: given by the app, and the settings page, install and the agent all see the same one. */
interface SandboxOwner {
    val sandboxState: SandboxState
    val sandboxTree: SandboxTree

    companion object {
        fun of(context: Context): SandboxOwner = context.applicationContext as? SandboxOwner
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement SandboxOwner to give the sandbox's shared state")
    }
}
