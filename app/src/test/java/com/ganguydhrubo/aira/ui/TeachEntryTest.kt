package com.ganguydhrubo.aira.ui

import com.ganguydhrubo.aira.core.learn.teach.TeachPhase
import com.ganguydhrubo.aira.core.learn.teach.TeachSession
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.teach.ui.showDone

class TeachEntryTest {
    private fun saved(goal: String) = TeachSession(id = "s1", goal = goal, phase = TeachPhase.Saved)

    /** After saving, coming back with a different goal: ask about the new goal first, and do not stay on the "Learned" page of the previous one. */
    @Test fun aNewGoalBringsBackTheIntroInsteadOfTheOldDonePage() {
        assertFalse(showDone(saved("Search renovation ideas on Pinterest"), "Find charging stations on the map"))
    }

    @Test fun enteringWithoutANewGoalStaysOnTheDonePage() {
        assertTrue(showDone(saved("Search renovation ideas on Pinterest"), null))
        assertTrue(showDone(saved("Search renovation ideas on Pinterest"), ""))
        assertTrue(showDone(saved("Search renovation ideas on Pinterest"), "Search renovation ideas on Pinterest"))
    }

    @Test fun onlyTheSavedPageIsDone() {
        assertFalse(showDone(saved("Goal").copy(phase = TeachPhase.Recording), "Another goal"))
        assertFalse(showDone(null, "Another goal"))
    }
}
