package com.ganguydhrubo.aira.settings.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parent of a settings sub-page: the top bar back button and the system back key share this one table [parent].
 * Before, each had its own copy, and plugins, lists and workflows skipped the parent on back and went straight to the settings home.
 */
class SettingsNavigationTest {
    @Test
    fun subPagesReturnToThePageTheyCameFrom() {
        assertEquals(SettingsPage.Home, SettingsPage.Home.parent())

        for (page in listOf(
            SettingsPage.Advanced, SettingsPage.AppAccess, SettingsPage.SmsLogin, SettingsPage.PhoneOps,
            SettingsPage.Calls, SettingsPage.DuringWork, SettingsPage.Capsule,
            SettingsPage.Language, SettingsPage.Notifications, SettingsPage.Recommendations,
            SettingsPage.Proactive, SettingsPage.Backup, SettingsPage.Pause,
        )) assertEquals("$page should go back to the settings home", SettingsPage.Home, page.parent())

        assertEquals(SettingsPage.DuringWork, SettingsPage.AppPace.parent())
        assertEquals(SettingsPage.Recommendations, SettingsPage.Checklists.parent())
        assertEquals(SettingsPage.Recommendations, SettingsPage.Workflows.parent())

        for (page in listOf(
            SettingsPage.Sandbox, SettingsPage.Plugins, SettingsPage.EnvVars, SettingsPage.Recovery,
            SettingsPage.ComputerAccess, SettingsPage.McpServers, SettingsPage.Root, SettingsPage.Developer,
        )) assertEquals("$page should go back to Advanced and other", SettingsPage.Advanced, page.parent())

        assertEquals(SettingsPage.Recovery, SettingsPage.SelfCheck.parent())
        assertEquals(SettingsPage.Developer, SettingsPage.DeviceDirectories.parent())
        assertEquals(SettingsPage.Developer, SettingsPage.RunStats.parent())
    }

    /** Every page can follow the parent chain back to the settings home, with no loop and without getting stuck in the middle. */
    @Test
    fun everyPageReachesHomeWithoutCycles() {
        for (page in SettingsPage.entries) {
            var current = page
            val seen = mutableSetOf<SettingsPage>()
            while (current != SettingsPage.Home) {
                assertTrue("$page back chain has a loop: $seen", seen.add(current))
                current = current.parent()
            }
        }
    }
}
