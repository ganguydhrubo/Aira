package com.ganguydhrubo.aira.core.screen.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRecognizerTest {
    private fun node(id: String, vararg anchors: String) = ScreenNode(id = id, app = "com.example.app", anchors = anchors.associateWith { 1 })

    @Test fun fullMatchRecognizesScreen() {
        val n = node("a", "About phone", "Settings", "More")
        val r = ScreenRecognizer.identify(setOf("About phone", "Settings", "More"), listOf(n))
        assertNotNull(r)
        assertEquals("a", r!!.id)
        assertEquals(setOf("About phone", "Settings", "More"), r.matched)
        assertEquals(1.0, r.confidence, 1e-9)
    }

    @Test fun missingOneAnchorStillRecognizes() {
        // A page with two structures "missing the banner": missing one skeleton anchor is still recognised (coverage < 1.0 tolerated)
        val n = node("a", "About phone", "Settings", "More")
        val r = ScreenRecognizer.identify(setOf("About phone", "Settings"), listOf(n))
        assertNotNull(r)
        assertEquals("a", r!!.id)
        assertEquals(setOf("About phone", "Settings"), r.matched)
        assertTrue(r.confidence >= 0.5)
    }

    @Test fun commonWordAcrossScreensDoesNotMergeThem() {
        // "OK" appears on both screens: seeing only this generic text, rarity pushes the confidence below the threshold, and it is not recognised as either screen
        val a = node("a", "Save", "OK")
        val b = node("b", "Cancel", "OK")
        assertNull(ScreenRecognizer.identify(setOf("OK"), listOf(a, b)))
    }

    @Test fun rarityDisambiguatesWhenUniqueAnchorAlsoPresent() {
        // Generic text + "Save" that belongs only to A -> recognise A, not B
        val a = node("a", "Save", "OK")
        val b = node("b", "Cancel", "OK")
        val r = ScreenRecognizer.identify(setOf("OK", "Save"), listOf(a, b))
        assertNotNull(r)
        assertEquals("a", r!!.id)
    }

    @Test fun screenNotInGraphReturnsNull() {
        val n = node("a", "About phone", "Settings")
        assertNull(ScreenRecognizer.identify(setOf("Title of a brand new screen"), listOf(n)))
    }

    @Test fun onlyFuzzyAnchorsReturnsNull() {
        // Two screens share "OK" and "Back", seeing only these vague texts -> below the threshold -> unknown
        val a = node("a", "OK", "Back", "About phone")
        val b = node("b", "OK", "Back", "Settings")
        assertNull(ScreenRecognizer.identify(setOf("OK", "Back"), listOf(a, b)))
    }
}
