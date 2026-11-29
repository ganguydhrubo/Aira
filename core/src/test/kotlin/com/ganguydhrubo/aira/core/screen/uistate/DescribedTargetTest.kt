package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.testing.button
import com.ganguydhrubo.aira.core.testing.field
import com.ganguydhrubo.aira.core.testing.label
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DescribedTargetTest {
    private val screen = listOf(
        label("@e1", "Log in"),
        button("@e2", "Log in", y = 300),
        button("@e3", "Follow", y = 400),
        button("@e4", "Follow", y = 500),
        button("@e5", "Sign in with email", y = 600),
        field("@e6", "Search items", y = 700).copy(placeholder = "Search items"),
        field("@e7", "Alice", y = 800, hint = false).copy(placeholder = "Recipient"),
        UiElement("@e8", "link", "Follow", 540, 2200, listOf(0, 880, 999, 960), null, true, false, false),
    )

    private fun match(text: String, role: String? = null, field: Boolean = false) = DescribedTarget.match(screen, ElementQuery(text, role, field))

    @Test fun uniqueExactNameIsFound() {
        assertEquals("@e5", (match("sign in with EMAIL") as DescribedMatch.Found).element.ref)
    }

    @Test fun sameTextOnALabelAndAButtonPicksTheOneThatCanBeTapped() {
        assertEquals("@e2", (match("Log in") as DescribedMatch.Found).element.ref)
    }

    @Test fun severalTappableMatchesAreAmbiguous() {
        val m = match("Follow") as DescribedMatch.Ambiguous
        assertEquals(listOf("@e3", "@e4", "@e8"), m.candidates.map { it.ref })
    }

    @Test fun roleNarrowsSameNamedElements() {
        assertEquals("@e8", (match("Follow", role = "LINK") as DescribedMatch.Found).element.ref)
        assertTrue(match("Follow", role = "button") is DescribedMatch.Ambiguous)
    }

    @Test fun exactMatchWinsOverPartialMatches() {
        val els = listOf(button("@e1", "Submit"), button("@e2", "Submit order"))
        assertEquals("@e1", (DescribedTarget.match(els, ElementQuery("Submit")) as DescribedMatch.Found).element.ref)
    }

    @Test fun partialTextIsUsedWhenNothingMatchesExactly() {
        assertEquals("@e5", (match("Sign in") as DescribedMatch.Found).element.ref)
    }

    @Test fun exactnessIsReported() {
        assertEquals(true, (match("sign in with email") as DescribedMatch.Found).exact)
        assertEquals(false, (match("Sign in") as DescribedMatch.Found).exact)
    }

    @Test fun disabledElementsDoNotCountAsActionable() {
        val off = button("@e1", "Next").copy(states = setOf(UiStates.DISABLED))
        val on = button("@e2", "Next", y = 300)
        assertEquals("@e2", (DescribedTarget.match(listOf(off, on), ElementQuery("Next")) as DescribedMatch.Found).element.ref)
    }

    @Test fun substringOnlyMatchesActionableElements() {
        val els = listOf(label("@e1", "Please read the terms first"), button("@e2", "Agree to the terms and continue", y = 300))
        // "terms" is only a phrase inside body text: the containment layer accepts only tappable ones
        assertEquals("@e2", (DescribedTarget.match(els, ElementQuery("terms")) as DescribedMatch.Found).element.ref)
        assertEquals(DescribedMatch.None, DescribedTarget.match(listOf(els[0]), ElementQuery("terms")))
    }

    @Test fun ambiguousListsActionableCandidatesFirst() {
        val els = listOf(label("@e1", "Follow"), label("@e2", "Follow", y = 300))
        assertEquals(listOf("@e1", "@e2"), (DescribedTarget.match(els, ElementQuery("Follow")) as DescribedMatch.Ambiguous).candidates.map { it.ref })
        val mixed = listOf(label("@e1", "Follow"), button("@e2", "Follow", y = 300), button("@e3", "Follow", y = 400))
        assertEquals(listOf("@e2", "@e3", "@e1"), (DescribedTarget.match(mixed, ElementQuery("Follow")) as DescribedMatch.Ambiguous).candidates.map { it.ref })
    }

    @Test fun neighbourIsTheClosestOtherText() {
        val els = listOf(label("@e1", "Alice", y = 290), button("@e2", "Follow", y = 300), label("@e3", "Bob", y = 600))
        assertEquals("Alice", DescribedTarget.neighbour(els[1], els))
    }

    @Test fun nothingMatching() {
        assertEquals(DescribedMatch.None, match("cart"))
        assertEquals(DescribedMatch.None, match("   "))
        assertEquals(DescribedMatch.None, match("Follow", role = "checkbox"))
    }

    @Test fun typingLooksOnlyAtInputFieldsAndTheirPlaceholders() {
        assertEquals("@e7", (match("Recipient", field = true) as DescribedMatch.Found).element.ref)
        assertEquals("@e6", (match("Search", field = true) as DescribedMatch.Found).element.ref)
        assertEquals(DescribedMatch.None, match("Log in", field = true))
    }
}
