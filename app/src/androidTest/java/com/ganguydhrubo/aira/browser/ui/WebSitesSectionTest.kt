package com.ganguydhrubo.aira.browser.ui

import com.ganguydhrubo.aira.EnglishUi
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.cap.web.SiteEntry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.ui.awaitOne
import com.ganguydhrubo.aira.ui.clickInDialog

/** Settings page "Website sign-in": the list, signing out of a single site (with the "may remain" hint), and signing out of all needs a second confirmation. */
@RunWith(AndroidJUnit4::class)
class WebSitesSectionTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun show(open: ((String) -> Unit)? = { calls += "open $it" }) {
        compose.setContent {
            Column {
                WebSitesSection(
                    WebSitesState(
                        sites = listOf(SiteEntry("shop.example.com", 1_000, true), SiteEntry("news.example.org", 2_000, false)),
                        onOpenLogin = open,
                        onLogout = { calls += "logout $it"; 2 },
                        onLogoutAll = { calls += "all" },
                    ),
                )
            }
        }
    }

    @Test
    fun listsSitesAndDataNote() {
        show()
        compose.onNodeWithText("shop.example.com").assertIsDisplayed()
        compose.onNodeWithText("news.example.org").assertIsDisplayed()
        compose.onNodeWithText(WEB_DATA_NOTE).assertIsDisplayed()
    }

    @Test
    fun logoutOneSiteWarnsItMayPersist() {
        show()
        compose.awaitOne("shop.example.com").performClick()
        compose.clickInDialog("Sign out of this site")
        assertEquals(listOf("logout shop.example.com"), calls)
        compose.onNodeWithText("Signed out of shop.example.com. $WEB_LOGOUT_PARTIAL").assertIsDisplayed()
    }

    @Test
    fun openLoginFromTheSiteDialog() {
        show()
        compose.awaitOne("news.example.org").performClick()
        compose.clickInDialog("Open sign-in")
        assertEquals(listOf("open news.example.org"), calls)
    }

    @Test
    fun logoutAllNeedsConfirmation() {
        show()
        compose.awaitOne("Sign out of all and clear web data").performClick()
        assertEquals(emptyList<String>(), calls)
        compose.clickInDialog("Sign out of all")
        assertEquals(listOf("all"), calls)
    }
}
