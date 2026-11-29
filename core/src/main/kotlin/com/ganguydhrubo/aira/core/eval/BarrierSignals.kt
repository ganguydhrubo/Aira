package com.ganguydhrubo.aira.core.eval

/**
 * Barriers visible on screen: the wording of each of the login wall and the human check (login box, verification-code input, sign-in-again button...).
 * Evaluation accepts a barrier reported by the model only when such wording is really on screen ([RunFacts.takeoverBarrier]), not just on the model's word.
 */
object BarrierSignals {
    private val SIGNALS = mapOf(
        "login" to listOf(
            "get verification code", "send verification code", "sms verification code", "enter your password", "password login", "verification code login", "phone number login", "scan to log in",
            "sign in again", "welcome, sign in", "sign in to view", "sign in", "log in",
        ),
        "captcha" to listOf("human verification", "security verification", "slide to verify", "drag the slider", "complete the verification", "verify you are human", "captcha", "not a robot"),
    )

    /** In [texts] (the element text of one screen), the wording of this barrier [kind] is present; false for an unknown barrier kind. */
    fun shows(kind: String, texts: List<String>): Boolean {
        val words = SIGNALS[kind] ?: return false
        val text = texts.joinToString("\n").lowercase()
        return words.any { it in text }
    }
}
