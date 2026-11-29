package com.ganguydhrubo.aira.core.screen.uistate

/**
 * The result of turning a wheel to a value. [reached] it got there; [value] the value shown now (null if it cannot be read), [from] the one shown at the start; [attempts] how many actions were done
 * (typing, one scroll, one drag each count as one); [method] the way finally used: text (typed directly), actions (accessibility scroll), drag (dragging);
 * [error] the reason when it did not get there (ref_expired, not_a_wheel, unknown_value, at_end, not_moving, not_reached...), [hint] the port's extra note.
 */
data class WheelOutcome(
    val reached: Boolean,
    val value: String?,
    val from: String?,
    val attempts: Int,
    val method: String,
    val error: String? = null,
    val hint: String? = null,
)
