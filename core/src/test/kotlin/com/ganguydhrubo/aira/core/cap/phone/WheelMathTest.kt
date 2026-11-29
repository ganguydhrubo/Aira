package com.ganguydhrubo.aira.core.cap.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WheelMathTest {
    @Test fun numbersOnWheelItems() {
        assertEquals(9, WheelMath.number("09"))
        assertEquals(9, WheelMath.number("9 am"))
        assertEquals(9, WheelMath.number(" 9 pm "))
        assertEquals(2026, WheelMath.number("2026 yr"))
        assertEquals(40, WheelMath.number("${0xFF14.toChar()}${0xFF10.toChar()}"))
        assertEquals(3, WheelMath.number("Week 3"))
        assertNull(WheelMath.number("AM"))
        assertNull(WheelMath.number(""))
        assertNull(WheelMath.number(null))
    }

    @Test fun matchingNumbersIgnoresPaddingAndUnits() {
        assertTrue(WheelMath.matches("09", "9"))
        assertTrue(WheelMath.matches("9", "09"))
        assertTrue(WheelMath.matches("40 min", "40"))
        assertTrue(WheelMath.matches("2026 yr", "2026"))
        assertFalse(WheelMath.matches("19", "9"))
        assertFalse(WheelMath.matches("4", "40"))
        assertFalse(WheelMath.matches(null, "9"))
    }

    /** The accessibility name of the selected item often carries a status word or unit: "Active, 21", "Selected, 21", "21 (selected)", "21 h". */
    @Test fun valueIsFoundInsideLabelsWithStateWords() {
        assertEquals(21, WheelMath.number("Active, 21"))
        assertEquals(21, WheelMath.number("Selected, 21"))
        assertEquals(21, WheelMath.number("21 (selected)"))
        assertEquals(21, WheelMath.number("21 h"))
        assertEquals(9, WheelMath.number("Active, 09"))
        assertTrue(WheelMath.matches("Active, 21", "21"))
        assertTrue(WheelMath.matches("Selected, 21", "21"))
        assertTrue(WheelMath.matches("Active, 07", "7"))
        assertFalse(WheelMath.matches("Active, 21", "1"))
        assertTrue(WheelMath.matches("Active, PM", "PM"))
        assertTrue(WheelMath.matches("PM (selected)", "PM"))
        assertFalse(WheelMath.matches("Active, AM", "PM"))
        // Only the value part is reported to the model
        assertEquals("21", WheelMath.clean("Active, 21"))
        assertEquals("21", WheelMath.clean("Selected, 21"))
        assertEquals("21", WheelMath.clean("21 (selected)"))
        assertEquals("21 h", WheelMath.clean("21 h"))
        assertEquals("Active, PM", WheelMath.clean("Active, PM"))
        assertEquals(null, WheelMath.clean(null))
    }

    /** Clock on a real device: the 24-hour hour and minute wheels both cycle, the selected item is called "Active, 21", with 20 and 22 above and below. */
    @Test fun stepsFromASelectedLabelWithStatePrefix() {
        val near = listOf("20", "Active, 21", "22")
        // When no cycle is visible go by the number difference (14 notches back; a cycling wheel can reach it too)
        assertEquals(-14, WheelMath.stepsTo(near, 1, "7"))
        // A 0-23 cycle seen before, or 23 -> 0 visible right now: take the nearer side, 10 notches forward
        assertEquals(10, WheelMath.stepsTo(near, 1, "7", knownModulus = 24))
        assertEquals(10, WheelMath.stepsTo(listOf("18", "19", "20", "Active, 21", "22", "23", "0"), 3, "7"))
        // Minutes: 21 -> 25 is 4 notches forward
        assertEquals(4, WheelMath.stepsTo(near, 1, "25"))
        assertEquals(1, WheelMath.stepsTo(listOf("Selected, 21", "22"), 0, "22"))
        assertEquals(-1, WheelMath.stepsTo(listOf("20 h", "21 h", "22 h"), 1, "20"))
    }

    @Test fun selectedItemPrefersTheSelectedFlag() {
        val items = listOf(WheelMath.Item("20", 100, 100), WheelMath.Item("Active, 21", 100, 180, selected = true), WheelMath.Item("22", 100, 260))
        assertEquals(1, WheelMath.selectedIndex(items, 260, 80))
        // None marked selected: the one on the center line
        assertEquals(2, WheelMath.selectedIndex(items.map { it.copy(selected = false) }, 260, 80))
    }

    /**
     * The stock number wheel sometimes reports only the two notches above and below (39, 41) and not the middle one: the neighbour nearest the center line (39) must not be taken as selected,
     * otherwise stopping at 40 would also read as 39. When items carry heights only the one covering the center line counts; otherwise the middle is inferred from the two above and below.
     */
    @Test fun missingCenterItemIsNotReplacedByANeighbour() {
        val pair = listOf(WheelMath.Item("39", 100, 100, height = 120), WheelMath.Item("41", 100, 340, height = 120))
        assertEquals(-1, WheelMath.selectedIndex(pair, 220, 240))
        val three = listOf(pair[0], WheelMath.Item("40", 100, 220, height = 80), pair[1])
        assertEquals(1, WheelMath.selectedIndex(three, 220, 120))
        assertEquals("40", WheelMath.between("39", "41"))
        assertEquals("00", WheelMath.between("59", "01"))
        assertEquals("23", WheelMath.between("22", "0"))
        assertEquals("0", WheelMath.between("23", "1"))
        assertEquals("1", WheelMath.between("12", "2"))
        assertEquals("12", WheelMath.between("11", "1"))
        assertEquals("12", WheelMath.between("1", "11"))
        assertEquals("12h", WheelMath.between("11h", "1h"))
        assertEquals("0", WheelMath.between("1", "59"))
        assertEquals("09h", WheelMath.between("08h", "10h"))
        assertEquals(null, WheelMath.between("39", "40"))
        assertEquals(null, WheelMath.between("5", "30"))
        assertEquals(null, WheelMath.between("AM", "PM"))
    }

    @Test fun columnDropsTitlesAndButtonsAroundTheWheel() {
        val items = listOf(
            WheelMath.Item("Hours", 100, 20),
            WheelMath.Item("20", 100, 300), WheelMath.Item("21", 100, 380), WheelMath.Item("22", 100, 460),
            WheelMath.Item("OK", 100, 900),
        )
        assertEquals(listOf("20", "21", "22"), WheelMath.column(items, 2).map { it.text })
        assertEquals(items.take(2), WheelMath.column(items.take(2), 1))
    }

    @Test fun matchingTextIsWholeOrAffix() {
        assertTrue(WheelMath.matches("New York City", "New York"))
        assertTrue(WheelMath.matches("PM", "pm"))
        assertTrue(WheelMath.matches("PM", "PM"))
        assertFalse(WheelMath.matches("AM", "PM"))
        assertFalse(WheelMath.matches("Newark", "New York City"))
    }

    @Test fun wrapLengthFromVisibleItems() {
        assertEquals(60, WheelMath.modulus(listOf("58", "59", "00", "01", "02")))
        assertEquals(24, WheelMath.modulus(listOf("22", "23", "0", "1")))
        assertEquals(12, WheelMath.modulus(listOf("11", "12", "1", "2")))
        assertNull(WheelMath.modulus(listOf("07", "08", "09")))
        assertNull(WheelMath.modulus(listOf("AM", "PM")))
        assertNull(WheelMath.modulus(listOf("5")))
    }

    @Test fun distanceTakesTheShortWayRoundWhenItWraps() {
        assertEquals(40, WheelMath.distance(0, 40, null))
        assertEquals(-20, WheelMath.distance(0, 40, 60))
        assertEquals(2, WheelMath.distance(59, 1, 60))
        assertEquals(-3, WheelMath.distance(2, 23, 24))
        assertEquals(10, WheelMath.distance(2026, 2036, null))
        assertEquals(0, WheelMath.distance(7, 7, 60))
    }

    @Test fun movedAcrossTheWrapIsOneStep() {
        assertEquals(1, WheelMath.moved("59", "00", 60))
        assertEquals(-59, WheelMath.moved("59", "00", null))
        assertNull(WheelMath.moved("AM", "PM", null))
    }

    @Test fun itemHeightIsTheMedianGap() {
        assertEquals(100, WheelMath.itemHeight(listOf(300, 100, 200, 400)))
        assertEquals(100, WheelMath.itemHeight(listOf(100, 200, 300, 600)))
        assertNull(WheelMath.itemHeight(listOf(100)))
        assertNull(WheelMath.itemHeight(emptyList()))
    }

    @Test fun selectedIsTheItemOnTheCenterLine() {
        assertEquals(2, WheelMath.selected(listOf(100, 200, 300, 400, 500), 310, 100))
        // None squarely on the center line (the whole wheel is elsewhere)
        assertEquals(-1, WheelMath.selected(listOf(100, 200), 900, 100))
        assertEquals(-1, WheelMath.selected(emptyList(), 0, null))
    }

    @Test fun stepsToVisibleTargetFollowsPosition() {
        val visible = listOf("AM", "PM")
        assertEquals(1, WheelMath.stepsTo(visible, 0, "PM"))
        assertEquals(-1, WheelMath.stepsTo(visible, 1, "AM"))
        // Numbers: if the target is in view go by position, if not by number difference (if a cycle is visible take the nearer side)
        assertEquals(2, WheelMath.stepsTo(listOf("07", "08", "09", "10", "11"), 2, "11"))
        assertEquals(31, WheelMath.stepsTo(listOf("07", "08", "09", "10", "11"), 2, "40"))
        assertEquals(-19, WheelMath.stepsTo(listOf("58", "59", "00", "01", "02"), 2, "41"))
        assertEquals(-31, WheelMath.stepsTo(listOf("07", "08", "09", "10", "11"), 2, "40", increasingForward = false))
        // Text list, target not in view: unknown
        assertNull(WheelMath.stepsTo(listOf("Paris", "Rome", "Oslo"), 1, "Lima"))
        assertNull(WheelMath.stepsTo(listOf("07"), 5, "9"))
    }

    @Test fun dragsSplitIntoWheelSizedPieces() {
        assertEquals(listOf(300), WheelMath.drags(3, 100, 400))
        assertEquals(listOf(400, 400, 200), WheelMath.drags(10, 100, 450))
        assertEquals(listOf(-200), WheelMath.drags(-2, 100, 400))
        assertEquals(emptyList<Int>(), WheelMath.drags(0, 100, 400))
        // At least one notch per drag
        assertEquals(listOf(100, 100), WheelMath.drags(2, 100, 50))
    }

    @Test fun calibrationFromWhatADragActuallyMoved() {
        assertEquals(120, WheelMath.calibrated(600, 5))
        assertEquals(120, WheelMath.calibrated(-600, -5))
        assertNull(WheelMath.calibrated(600, 0))
    }

    @Test fun wheelShapeIsShortCenteredEvenlySpacedValues() {
        fun items(vararg t: String, x: Int = 500, gap: Int = 100) = t.mapIndexed { i, s -> WheelMath.Item(s, x, 200 + i * gap) }
        assertTrue(WheelMath.looksLikeWheel(items("08", "09", "10", "11", "12"), 400, 600))
        assertTrue(WheelMath.looksLikeWheel(items("AM", "PM", "Night"), 400, 600))
        // Left-aligned settings items, too long text, duplicates, too few, uneven gaps do not count
        assertFalse(WheelMath.looksLikeWheel(items("Wi-Fi", "Bluetooth", "Display", x = 120), 0, 1000))
        assertFalse(WheelMath.looksLikeWheel(items("Do not forget the meeting at three", "OK", "Got it"), 400, 600))
        assertFalse(WheelMath.looksLikeWheel(items("1", "1", "1"), 400, 600))
        assertFalse(WheelMath.looksLikeWheel(items("1", "2"), 400, 600))
        assertFalse(WheelMath.looksLikeWheel(listOf(WheelMath.Item("1", 500, 100), WheelMath.Item("2", 500, 200), WheelMath.Item("3", 500, 500)), 400, 600))
    }
}
