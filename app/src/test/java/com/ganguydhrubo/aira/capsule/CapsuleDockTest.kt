package com.ganguydhrubo.aira.capsule

import com.ganguydhrubo.aira.cap.phone.a11y.OverlayArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapsuleDockTest {
    // 1000x2000 screen, status bar 80, bottom gesture bar 40; the visible capsule is 30 from the edge, 20 from top and bottom, shadow margin 10
    private val area = DockArea.of(OverlayArea(1000, 2000, insetTop = 80, insetBottom = 40), margin = 30, gap = 20, room = 10)

    @Test fun areaAvoidsBarsAndKeepsMargins() {
        assertEquals(DockArea(1000, left = 20, top = 90, right = 980, bottom = 1950, edgeLeft = -10, edgeRight = 1010), area)
    }

    @Test fun fractionAndYRoundTrip() {
        assertEquals(90, CapsuleDocking.y(0f, area, 100))
        assertEquals(1850, CapsuleDocking.y(1f, area, 100))
        assertEquals(970, CapsuleDocking.y(0.5f, area, 100))
        assertEquals(0.5f, CapsuleDocking.fraction(970, area, 100), 0.001f)
        // Clamped when out of range
        assertEquals(0f, CapsuleDocking.fraction(-500, area, 100))
        assertEquals(1f, CapsuleDocking.fraction(5000, area, 100))
        assertEquals(90, CapsuleDocking.y(-3f, area, 100))
    }

    @Test fun sameFractionAfterRotation() {
        val landscape = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        val f = CapsuleDocking.fraction(CapsuleDocking.y(0.25f, area, 100), area, 100)
        val y = CapsuleDocking.y(f, landscape, 100)
        // Landscape: top 50, bottom 990, a quarter of the range of 840
        assertEquals(50 + 210, y)
        // Notch on the left: when docked left it makes way for it
        assertEquals(100, CapsuleDocking.dockedX(DockSide.Left, landscape, 200))
        assertEquals(1780, CapsuleDocking.dockedX(DockSide.Right, landscape, 200))
    }

    @Test fun tallerWindowMovesUpToFit() {
        // Card 600 tall, does not fit when placed down from the capsule height
        assertEquals(1950 - 600, CapsuleDocking.fitY(CapsuleDocking.y(1f, area, 100), area, 600))
        assertEquals(500, CapsuleDocking.fitY(500, area, 600))
        // Taller than the whole range: sticks to the top
        assertEquals(90, CapsuleDocking.fitY(500, area, 5000))
    }

    @Test fun dragStopsAtTheScreenEdge() {
        assertEquals(-10, CapsuleDocking.dragX(-300, area, 200))
        assertEquals(1010 - 200, CapsuleDocking.dragX(5000, area, 200))
        assertEquals(400, CapsuleDocking.dragX(400, area, 200))
    }

    @Test fun tuckedBallStartsAtThePhysicalEdge() {
        // A dot dragged out of the half-circle sits against the solid edge (the visible part runs from 0 to 1000), and follows the hand from there
        assertEquals(-10, CapsuleDocking.tuckedX(DockSide.Left, area, 56))
        assertEquals(1010 - 56, CapsuleDocking.tuckedX(DockSide.Right, area, 56))
        assertEquals(-10, CapsuleDocking.dragX(CapsuleDocking.tuckedX(DockSide.Left, area, 56) - 400, area, 56))
        assertEquals(1010 - 56, CapsuleDocking.dragX(CapsuleDocking.tuckedX(DockSide.Right, area, 56) + 400, area, 56))
    }

    @Test fun releaseSnapsToTheNearestSide() {
        assertEquals(CapsuleDock(DockSide.Left, 0f), CapsuleDocking.release(250, 90, 200, 100, area))
        assertEquals(DockSide.Right, CapsuleDocking.release(450, 500, 200, 100, area).side)
        assertEquals(DockSide.Left, CapsuleDocking.release(380, 500, 200, 100, area).side)
        assertEquals(20, CapsuleDocking.dockedX(DockSide.Left, area, 200))
        assertEquals(780, CapsuleDocking.dockedX(DockSide.Right, area, 200))
        // With the notch on the left the width made way for differs on the two sides: left 100, right 20
        val lopsided = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        assertEquals(100, CapsuleDocking.edgeOffset(DockSide.Left, lopsided))
        assertEquals(20, CapsuleDocking.edgeOffset(DockSide.Right, lopsided))
    }

    @Test fun keyboardPushesTheRangeUp() {
        // Keyboard top at 1200: the visible part is 20 above it
        val up = area.above(1200, gap = 20, room = 10)
        assertEquals(1190, up.bottom)
        assertEquals(1190 - 600, CapsuleDocking.fitY(CapsuleDocking.y(1f, area, 100), up, 600))
        assertEquals(area, area.above(null, 20, 10))
        // Keyboard taller than the allowed range: does not go past the top
        assertEquals(area.top, area.above(10, 20, 10).bottom)
    }

    @Test fun keyboardDragSavesTheReleaseHeightInTheFullArea() {
        val up = area.above(1200, gap = 20, room = 10)
        val releaseY = 900
        val dock = CapsuleDocking.release(450, releaseY, 200, 100, up, fractionArea = area)

        // The release fraction is recorded against the full area; place after the edge animation ends still restores the release height, and so does a direct place without animation
        assertEquals((releaseY - area.top) / (area.bottom - area.top - 100).toFloat(), dock.fraction, 0.0001f)
        assertEquals(releaseY, CapsuleDocking.y(dock.fraction, area, 100))
        assertEquals(releaseY, CapsuleDocking.fitY(CapsuleDocking.y(dock.fraction, area, 100), up, 100))
        // After the keyboard closes it still returns to this height
        assertEquals(releaseY, CapsuleDocking.fitY(CapsuleDocking.y(dock.fraction, area, 100), area, 100))

        // After rotation the same full-area fraction is still used, then clamped by the keyboard range of the new orientation
        val landscape = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        val landscapeUp = landscape.above(600, gap = 20, room = 10)
        val rotatedY = CapsuleDocking.y(dock.fraction, landscape, 100)
        assertEquals(rotatedY, CapsuleDocking.fitY(rotatedY, landscapeUp, 100))
    }

    @Test fun cardKeepsTheTallestImeOfThisRound() {
        val jump = 300
        // Keyboard up: top at 1200, record it
        assertEquals(1200, CapsuleDocking.tallestImeTop(null, 1200, jump))
        // Typing pinyin adds a candidate row (keyboard grows taller, top goes to 1120): follow at once, so the card is not left behind the keyboard
        assertEquals(1120, CapsuleDocking.tallestImeTop(1200, 1120, jump))
        // The candidate row retracts (top back to 1200): only one row shorter, do not follow
        assertEquals(1120, CapsuleDocking.tallestImeTop(1120, 1200, jump))
        // Switch to a slightly taller keyboard nearby (shorter by less than a threshold): do not follow either
        assertEquals(1120, CapsuleDocking.tallestImeTop(1120, 1400, jump))
        // Switch to the emoji panel and back, a sudden big drop: follow, and the card is restored
        assertEquals(1500, CapsuleDocking.tallestImeTop(1120, 1500, jump))
        // Keyboard closes: clear, and record afresh the next time it pops up
        assertNull(CapsuleDocking.tallestImeTop(1500, null, jump))
    }

    // ---------- Card ----------

    /** Window height of the tallest card (visible 1160 tall) with the top and bottom shadow margins. */
    private val full = 1160 + 20

    @Test fun cardCapIsAShareOfTheScreen() {
        // Screen 2000 tall: at most 58%, and if it fits that is it (a chat card is this tall, a task card at most this tall)
        assertEquals(1160, CardDocking.maxHeight(2000, area, room = 10))
        // Keyboard up (top at 1200): pulled above it, the middle part becomes shorter
        val up = area.above(1200, gap = 20, room = 10)
        assertEquals(1190 - 90 - 20, CardDocking.maxHeight(2000, up, room = 10))
        // Landscape: computed by the landscape height
        val landscape = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        assertEquals(580, CardDocking.maxHeight(1000, landscape, room = 10))
    }

    @Test fun cardTopFollowsItsFraction() {
        // The top is placed by fraction between 90..(1950 - tallest card): tallest card middle, top, bottom
        assertEquals(90 + 340, CardDocking.y(0.5f, area, area, full, full))
        assertEquals(90, CardDocking.y(0f, area, area, full, full))
        assertEquals(1950 - full, CardDocking.y(1f, area, area, full, full))
        // The same fraction after rotation
        val landscape = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        assertEquals(50 + 170, CardDocking.y(0.5f, landscape, landscape, 600, 600))
    }

    @Test fun shorterTaskCardSharesTheTopWithTheChatCard() {
        // A task card is only 500 tall by content: its top is the same as a chat card of the same fraction, and it is shorter downward
        for (f in listOf(0f, 0.3f, 0.5f, 1f)) {
            assertEquals(CardDocking.y(f, area, area, full, full), CardDocking.y(f, area, area, full, 500))
        }
        // A fraction recorded earlier for a fixed-height card is read as the top fraction: the chat card goes back to where it was
        assertEquals(CapsuleDocking.y(0.7f, area, full), CardDocking.y(0.7f, area, area, full, full))
    }

    @Test fun switchingCardsKeepsTheTopAndShiftsUpOnlyWhenItOverflows() {
        val top = CardDocking.y(1f, area, area, full, 500)
        // Task card switches to chat card: it fits, the top stays put, and it grows downward
        assertEquals(top, CardDocking.y(1f, area, area, full, full))
        // Keyboard up (top at 1200): a short card that fits stays; a chat card (shortened to 1100 + shadow margin) shifts up just enough to fit
        val up = area.above(1200, gap = 20, room = 10)
        val shortTop = CardDocking.y(0f, area, up, full, 500)
        assertEquals(90, shortTop)
        assertEquals(90 + 204, CardDocking.y(0.3f, area, up, full, 500))
        assertEquals(1190 - 700, CardDocking.y(1f, area, up, full, 700))
        assertEquals(90, CardDocking.y(0.5f, area, up, full, 1100))
    }

    @Test fun cardDragStaysOnScreenAndRemembersTheTopFraction() {
        assertEquals(90, CardDocking.dragY(430, -1000f, area, area, full, full))
        assertEquals(1950 - full, CardDocking.dragY(430, 2000f, area, area, full, full))
        assertEquals(530, CardDocking.dragY(430, 100f, area, area, full, full))
        // A short task card dragged down to the bottom: the top stops where a chat card also fits, and the recorded fraction stays within range
        assertEquals(1950 - full, CardDocking.dragY(430, 2000f, area, area, full, 500))
        assertEquals(1f, CardDocking.release(1950 - full, area, full))
        assertEquals(0.5f, CardDocking.release(430, area, full), 0.001f)
        // Recorded against the range without keyboard avoidance: after the keyboard closes it stays in place, and the top is the same for a different height
        assertEquals(430, CardDocking.y(CardDocking.release(430, area, full), area, area, full, full))
        assertEquals(430, CardDocking.y(CardDocking.release(430, area, full), area, area, full, 500))
        // Dragging while the keyboard is up: the whole card does not go above it
        val up = area.above(1200, gap = 20, room = 10)
        assertEquals(1190 - 500, CardDocking.dragY(430, 2000f, area, up, full, 500))
    }
}
