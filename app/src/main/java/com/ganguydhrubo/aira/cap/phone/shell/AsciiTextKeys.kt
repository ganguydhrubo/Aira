package com.ganguydhrubo.aira.cap.phone.shell

/** The result of synchronous keyboard injection and the ASCII range; control characters may trigger other editor actions and are not used as text input. */
internal object AsciiTextKeys {
    const val NOT_SENT = 0
    const val DISPATCHED = 1
    const val UNCONFIRMED = 2

    fun supports(text: String): Boolean = text.length in 1..256 && text.all { it in ' '..'~' }
}
