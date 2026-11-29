package com.ganguydhrubo.aira.cap.sandbox

import com.ganguydhrubo.aira.chat.ProjectStore

/**
 * Sandbox workspace identity: it belongs either to a single conversation ([Conversation]) or to a whole project ([Project]).
 *
 * Conversations and the built-in fixed workspaces (`self-check`, `mcp-settings`) keep the original ID as the transport identity ([wire]),
 * with host directory `c-<id>` (or `h-<hash>`); a project workspace uses `p:<id>` as the transport identity, with host directory `p-<id>`.
 * A valid conversation id contains no `:`, so the two never clash in disk directories or serialisation keys.
 */
sealed interface WorkspaceKey {
    val wire: String

    data class Conversation(val id: String) : WorkspaceKey {
        override val wire: String get() = id
    }

    data class Project(val id: String) : WorkspaceKey {
        init {
            require(ProjectStore.isValidId(id)) { "invalid project workspace id: $id" }
        }

        override val wire: String get() = "$PROJECT_PREFIX$id"
    }

    companion object {
        private const val PROJECT_PREFIX = "p:"

        fun parse(wire: String): WorkspaceKey =
            if (wire.startsWith(PROJECT_PREFIX)) {
                val id = wire.removePrefix(PROJECT_PREFIX)
                if (ProjectStore.isValidId(id)) Project(id) else Conversation(wire)
            } else {
                Conversation(wire)
            }
    }
}
