package com.ganguydhrubo.aira.core.cap.web.cdp

import com.ganguydhrubo.aira.core.screen.uistate.DOUBLE_TAP_GAP_MS
import kotlinx.coroutines.delay

/**
 * Double-click: press and release twice at the same point, the second clickCount is 2, and the page receives click, click, dblclick (the same as a real person's double-click).
 * The gap between the two is [gapMs], within the time limit in which the browser recognises a double-click.
 */
suspend fun InputTrack.mouseDoubleClick(x: Double, y: Double, gapMs: Long = DOUBLE_TAP_GAP_MS) {
    mouse("mouseMoved", x, y, "none", 0, 0)
    mouse("mousePressed", x, y, "left", 1, 1)
    mouse("mouseReleased", x, y, "left", 0, 1)
    delay(gapMs)
    mouse("mousePressed", x, y, "left", 1, 2)
    mouse("mouseReleased", x, y, "left", 0, 2)
}
