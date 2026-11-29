package com.ganguydhrubo.aira.about.ui

import org.junit.Rule
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.about.CheckStatus
import com.ganguydhrubo.aira.about.ReleaseInfo
import com.ganguydhrubo.aira.about.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutCopyTest {
    @get:Rule val texts = PlainTexts()

    private val r020 = ReleaseInfo("0.2.0", "Aira 0.2.0", "- New", "2026-11-05", "https://github.com/ganguydhrubo/Aira/releases/tag/v0.2.0", null)
    private val r010 = r020.copy(version = "0.1.0")

    @Test
    fun checkRowStates() {
        assertEquals(AboutCopy.CheckValue(null), AboutCopy.checkValue(UpdateState()))
        assertTrue(AboutCopy.checkValue(UpdateState(status = CheckStatus.Checking)).spinner)
        // Cannot connect, but a new version was found earlier: still show that there is a new version
        assertTrue(AboutCopy.checkValue(UpdateState(latest = r020, update = r020, status = CheckStatus.Failed)).dot)
    }
}
