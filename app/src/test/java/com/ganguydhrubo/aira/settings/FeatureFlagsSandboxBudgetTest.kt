package com.ganguydhrubo.aira.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** Total sandbox command time per task: 30 minutes by default, only those tiers are accepted, other values count as the default. */
class FeatureFlagsSandboxBudgetTest {
    @Test fun defaultsToThirtyMinutesAndKeepsOnlyKnownTiers() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val flags = FeatureFlags(prefs)
        assertEquals(30, flags.sandboxBudgetMinutes())
        flags.setSandboxBudgetMinutes(120)
        assertEquals(120, flags.sandboxBudgetMinutes())
        flags.setSandboxBudgetMinutes(30)
        assertEquals(30, flags.sandboxBudgetMinutes())
        // Values outside the tiers (hand-edited, or a tier removed later) count as the default
        flags.setSandboxBudgetMinutes(45)
        assertEquals(30, flags.sandboxBudgetMinutes())
        prefs.edit().putInt("sandbox_budget_limit_minutes", 7).commit()
        assertEquals(30, flags.sandboxBudgetMinutes())
    }
}
