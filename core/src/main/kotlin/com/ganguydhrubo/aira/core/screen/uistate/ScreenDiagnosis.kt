package com.ganguydhrubo.aira.core.screen.uistate

enum class ScreenState(val wire: String) {
    NORMAL("normal"),
    /** No window or no readable element. */
    BLANK("blank"),
    /** The UI keeps changing and has not finished loading. */
    LOADING("loading"),
    /** A screenshot-protected page established on clear evidence. */
    PROTECTED("protected"),
    /** The picture is persistently unusable; black pixels alone cannot prove whether it is screenshot protection or the virtual screen did not composite any content. */
    CAPTURE_UNAVAILABLE("capture_unavailable"),
    /** Pages such as login, captcha and payment that the user must handle personally. */
    NEEDS_HUMAN("needs_human"),
}

/**
 * [takeoverReason] is the reason suggested for hand_to_user; [cause] is a short explanation of the basis of the judgement.
 * Exception: [ScreenDiagnosis.UNSUPPORTED_BROWSER] (the website rejects the built-in browser) needs no person, state is NORMAL, needsHuman is false, and the route should change.
 */
data class ScreenCheck(
    val state: ScreenState,
    val currentApp: String?,
    val needsHuman: Boolean,
    val takeoverReason: String? = null,
    val cause: String? = null,
)

/**
 * Facts collected by the port. [blackFrames] is, for each time the UI was quiet, whether the picture was all black, in time order; empty when no picture could be had.
 * [hasWindow] means there is an app window whose root node can be read; [anyWindow] means there is an app window (counts even if the root node cannot be read).
 * [foregroundApp] is the foreground app known from the focused window or the top task when no window can be read; null if unknown.
 */
data class ScreenFacts(
    val currentApp: String?,
    val hasWindow: Boolean,
    val readableElements: Int,
    val changing: Boolean,
    val blackFrames: List<Boolean>,
    val texts: List<String>,
    val passwordField: Boolean,
    val anyWindow: Boolean = hasWindow,
    val foregroundApp: String? = null,
)

object ScreenDiagnosis {
    /** Not a single app window on the screen (this is how it is right after the virtual screen is just created). */
    const val NO_WINDOW = "no window"
    const val UNREADABLE_WINDOW = "unreadable window"
    const val DISPLAY_CAPTURE_UNAVAILABLE = "display_capture_unavailable"
    const val DISPLAY_CAPTURE = "display_capture"
    /** Web: the site does not support the built-in browser (asks to change browser or download the app). */
    const val UNSUPPORTED_BROWSER = "unsupported_browser"

    private val CAPTCHA = listOf(
        "captcha", "security verification", "slider verification", "drag the slider", "slide to complete", "please complete the verification", "verify you are human", "not a robot",
    )
    private val PAYMENT = listOf(
        "payment password", "pay password", "confirm payment", "confirm pay", "pay now", "enter password to pay", "enter your password to pay",
    )
    private val SMS_CODE = listOf(
        "get code", "send code", "verification code", "sms verification code", "sms code", "get verification code", "send verification code",
    )

    /** The first payment wording in the on-screen text (confirm payment, payment password and the like); null if none. */
    fun paymentText(texts: List<String>): String? {
        val text = texts.joinToString("\n").lowercase()
        return PAYMENT.firstOrNull { it in text }
    }

    fun classify(f: ScreenFacts): ScreenCheck {
        val text = f.texts.joinToString("\n").lowercase()
        fun hit(words: List<String>) = words.firstOrNull { it in text }
        fun human(reason: String, cause: String) = ScreenCheck(ScreenState.NEEDS_HUMAN, f.currentApp, true, reason, cause)

        // The picture may also be all black briefly when the page switches: if the UI is still changing, treat it as loading
        if (f.changing && f.blackFrames.any { it }) {
            return ScreenCheck(ScreenState.LOADING, f.currentApp, false, cause = "black frame while the screen keeps changing")
        }
        val human = when {
            hit(CAPTCHA) != null -> "captcha" to "captcha text: ${hit(CAPTCHA)}"
            hit(PAYMENT) != null -> "payment" to "payment text: ${hit(PAYMENT)}"
            f.passwordField -> "login" to "password field"
            hit(SMS_CODE) != null -> "login" to "verification code text: ${hit(SMS_CODE)}"
            else -> null
        }
        // All black at both quiet moments, so all that is certain is the picture cannot be used. Black pixels cannot tell a secure window from a failed virtual-screen composite.
        // If the tree is adequate, degrade to controls; only when the tree has no information too does the user need to take over on their own screen.
        if ((f.hasWindow || f.anyWindow || f.foregroundApp != null) && f.blackFrames.size >= 2 && f.blackFrames.all { it }) {
            val needsHuman = human != null || f.readableElements == 0
            return ScreenCheck(
                ScreenState.CAPTURE_UNAVAILABLE,
                f.currentApp ?: f.foregroundApp,
                needsHuman,
                if (needsHuman) human?.first ?: DISPLAY_CAPTURE else null,
                "frames stay black; secure window and display rendering failure cannot be distinguished",
            )
        }
        human?.let { (reason, cause) -> return human(reason, cause) }
        // Event activity alone is not evidence that usable content is still loading:
        // animations, timers and video can keep emitting events indefinitely.
        if (f.changing && (!f.hasWindow || f.readableElements == 0)) {
            return ScreenCheck(ScreenState.LOADING, f.currentApp, false, cause = "screen keeps changing without readable content")
        }
        if (!f.hasWindow || f.readableElements == 0) {
            val cause = when {
                f.hasWindow -> "no readable elements"
                f.anyWindow || f.foregroundApp != null -> UNREADABLE_WINDOW
                else -> NO_WINDOW
            }
            return ScreenCheck(ScreenState.BLANK, f.currentApp ?: f.foregroundApp, false, cause = cause)
        }
        return ScreenCheck(ScreenState.NORMAL, f.currentApp, false)
    }
}
