package com.ganguydhrubo.aira.cap.phone.shell

import com.ganguydhrubo.aira.core.tool.LinkPolicy

/** Two judgements before the shell service opens a link; independent of Android classes, and unit tests call it directly. */
internal object ShellLinks {
    /** Returns [ShellService.START_INVALID_LINK] when the link is not allowed to open, null when allowed. The dispatcher has already checked, and it is checked once more here. */
    fun refuse(action: String?, uri: String?, pkg: String?): Int? =
        if (LinkPolicy.check(action, uri, pkg) != null) ShellService.START_INVALID_LINK else null

    /** If one of the apps that can open the link has a task on the main screen it counts as in use; when none can be resolved it cannot be seen clearly and is also handled as in use. */
    fun inUse(candidates: List<String>, onMainScreen: Set<String>): Boolean =
        candidates.isEmpty() || candidates.any { it in onMainScreen }
}
