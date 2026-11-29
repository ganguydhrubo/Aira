package com.ganguydhrubo.aira.cap.phone.a11y

import com.ganguydhrubo.aira.core.safety.gate.IrreversibleDetector
import kotlin.math.hypot

/**
 * Pure-logic criteria for the click channel fallback:
 * - [mayBeOutward]: when the button text or resource ID looks like an outward or irreversible action such as send, submit, pay, delete, confirm, the second channel does not tap again, better to try only once;
 * - [pickTarget]: when a coordinate tap has no effect, among the clickable targets containing (x, y) pick the one of smallest area that does not exceed the whole-screen share limit and switch to a node tap.
 */
internal object ClickFallback {
    /** When looking up clickable nodes by coordinate, the target area is at most this share of the whole screen and the height at most this share of the screen height (excluding full-screen or half-screen background containers). */
    const val MAX_AREA_SHARE = 0.35
    const val MAX_HEIGHT_SHARE = 0.50
    private const val MAX_BUTTON_LABEL_LEN = 24

    private val CONFIRM_WORDS = setOf(
        "ok", "okay", "confirm", "done", "yes", "allow", "agree",
    )
    private val OUTWARD_ID_WORDS = setOf(
        "send", "submit", "pay", "payment", "checkout", "order",
        "delete", "remove", "confirm", "post", "publish", "reply",
    )

    /**
     * Toggle-type buttons: a second tap on the second channel would turn back off the state just turned on (favourite, follow, like, mute),
     * or start again (answer, dial). A self-drawn icon that only changes colour differs by under 3 cells on screen and the tree does not change either, so only the name can block it.
     */
    private val STATEFUL_CALL = setOf("answer", "dial", "call", "hangup")
    private val STATEFUL_EN = setOf(
        "follow", "following", "unfollow", "like", "liked", "favorite", "favourite",
        "subscribe", "subscribed", "mute", "muted",
    )
    private val ID_SPLIT = Regex("(?=[A-Z])|[/_\\-.:]+")

    /** A clickable candidate containing a point: [item] the caller's object, [left]/[top]/[right]/[bottom] are pixel bounds clipped to the screen. */
    data class Candidate<T>(
        val item: T,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val label: String? = null,
        val resourceId: String? = null,
        val scrollable: Boolean = false,
        val webView: Boolean = false,
    ) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val area: Long get() = width.toLong() * height
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
    }

    /**
     * Returns true when the name or resource ID looks like a send, submit, pay, delete or confirm button, or is a toggle-type button,
     * and does not automatically tap on the second channel: better that this tap does nothing than turn back off the state just turned on or start again.
     * When [clickable] is true (the default), [label] and the irreversible judgement before a tap (elementHit of IrreversibleDetector) look at the same kind of names:
     * the node tapped, its clickable ancestor, a candidate; a nameless clickable container's name is the text of its child nodes joined together. Then irreversible words, as there, do not look at the total length:
     * English buttons often carry an object ("Send message to ..."), and a container's name often carries an amount ("Pay now $1,299.00 (incl. shipping ...)").
     * Passing false is for non-clickable body text in the area tapped, and only those within [MAX_BUTTON_LABEL_LEN] characters are checked.
     */
    fun mayBeOutward(label: String?, resourceId: String?, clickable: Boolean = true): Boolean {
        val trimmed = label?.trim().orEmpty()
        val short = trimmed.isNotEmpty() && trimmed.length <= MAX_BUTTON_LABEL_LEN
        if ((short || (clickable && trimmed.isNotEmpty())) && IrreversibleDetector.matchName(trimmed) != null) return true
        // Confirm words and English toggle words are compared as whole strings, while toggle-type labels with a count suffix are long body text that easily appears, so only short ones are checked
        if (short) {
            val norm = trimmed.filterNot(Char::isWhitespace).lowercase().trimEnd { !it.isLetterOrDigit() }
            if (norm in CONFIRM_WORDS) return true
            if (norm in STATEFUL_EN || norm in STATEFUL_CALL) return true
        }
        if (!resourceId.isNullOrBlank()) {
            val tail = resourceId.substringAfterLast('/')
            val words = tail.split(ID_SPLIT).map { it.lowercase() }.filter { it.isNotEmpty() }
            if (words.any { it in OUTWARD_ID_WORDS || it in STATEFUL_EN }) return true
        }
        return false
    }

    /**
     * Picks from the candidates the smallest clickable target that contains ([x], [y]), is not a scrolling container, not a WebView, not an outward action and not oversize;
     * when areas are equal the one whose center is nearest ([x], [y]) is chosen.
     */
    fun <T> pickTarget(
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int,
        candidates: Iterable<Candidate<T>>,
    ): T? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val maxArea = (screenWidth.toLong() * screenHeight * MAX_AREA_SHARE).toLong()
        val maxHeight = (screenHeight * MAX_HEIGHT_SHARE).toInt()
        return candidates
            .filter { c ->
                !c.scrollable && !c.webView &&
                    c.width > 0 && c.height in 1..maxHeight &&
                    c.area in 1..maxArea &&
                    c.contains(x, y) &&
                    !mayBeOutward(c.label, c.resourceId)
            }
            .minWithOrNull(
                compareBy<Candidate<T>> { it.area }
                    .thenBy { hypot((it.centerX - x).toDouble(), (it.centerY - y).toDouble()) }
            )?.item
    }
}
