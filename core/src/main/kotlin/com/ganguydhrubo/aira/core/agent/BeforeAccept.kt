package com.ganguydhrubo.aira.core.agent

/**
 * The moment (a seam) just before a reply with no calls is accepted as the final answer: from outside one more sentence can be inserted here, for example words the user sent again while the task was running.
 * [Accept] accepts as usual (then goes to checking); [Continue] does not accept, hands [note] to the model as a reminder, and the task carries on.
 */
sealed interface BeforeAccept {
    data object Accept : BeforeAccept
    data class Continue(val note: String) : BeforeAccept
}
