package com.ganguydhrubo.aira.chat

import com.ganguydhrubo.aira.settings.ModelChoice

/**
 * A conversation's own run settings, stored in `<id>.settings.json` in the conversation directory.
 * [main] being null means follow the global main model; conversation settings only affect the next task.
 */
data class ConversationSettings(
    val main: ModelChoice? = null,
)
