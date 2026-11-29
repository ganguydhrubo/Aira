package com.ganguydhrubo.aira.capsule

import com.ganguydhrubo.aira.chat.CurrentChat

/**
 * Which conversation the card continues when the idle icon is opened (pure logic): the one the user is in inside the app ([current], see [CurrentChat]); with no record, it continues
 * the most recent one the caller read out ([recent], only present right after the process starts or when an old version left no record); if neither exists it is a new conversation card.
 *
 * [title] gives the title of conversation [CurrentChat.Open.id] (set by the user, or the first sentence), or null if there is none yet.
 */
object CapsuleIdle {
    fun chat(current: CurrentChat?, recent: CardView.Chat?, title: (String) -> String? = { null }): CardView.Chat = when (current) {
        null -> recent ?: CardView.Chat(null)
        CurrentChat.Fresh -> CardView.Chat(null, fresh = true)
        // Remember it as "the one the user is in right now": results that have finished but are still pending in other conversations do not take the card over (see [CapsuleCards.of])
        is CurrentChat.Open -> CardView.Chat(current.id, title = title(current.id), current = true)
    }
}
