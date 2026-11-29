package com.ganguydhrubo.aira.selfcheck

/**
 * In the self-check, pressing back and waiting for the page to leave: the press made while the keyboard was up is first used by Android to dismiss the keyboard (or to clear text not yet committed), and does not count as one;
 * only when the page is still there after [tries] presses with no keyboard up does it count as failed. At most [maxPresses] presses in total, so it will not keep pressing if the keyboard cannot be dismissed.
 */
internal object BackPresses {
    suspend fun until(
        tries: Int,
        maxPresses: Int,
        keyboardUp: suspend () -> Boolean,
        press: suspend () -> Unit,
        left: suspend () -> Boolean,
    ): Boolean {
        var counted = 0
        var presses = 0
        while (counted < tries && presses < maxPresses) {
            val keyboard = keyboardUp()
            press()
            presses++
            if (left()) return true
            if (!keyboard) counted++
        }
        return false
    }
}
