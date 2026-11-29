package com.ganguydhrubo.aira.voicecall

/** Which conversation a call hangs on: it must land on the same one every time it is opened, so what was said in earlier calls can be picked up. */
object VoiceCallConversation {
    /**
     * [showing] is the conversation the chat page has open right now. A task session dispatched by the front desk (one whose front-desk session [parentOf] can give) does not take the call; it goes back to its front-desk session;
     * when the chat page is a blank new conversation, [claim] takes the next one (the chat page also stays on it), so the next time it is opened it is still that one, and a new one is not opened every time.
     */
    fun pick(showing: String?, parentOf: (String) -> String?, claim: () -> String): String =
        showing?.let { parentOf(it) ?: it } ?: claim()
}
