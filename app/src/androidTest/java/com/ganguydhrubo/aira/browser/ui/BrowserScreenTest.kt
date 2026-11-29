package com.ganguydhrubo.aira.browser.ui

import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.browser.AddressInput
import com.ganguydhrubo.aira.browser.BrowserPage
import com.ganguydhrubo.aira.browser.BrowserTab
import com.ganguydhrubo.aira.browser.FavoriteSite
import com.ganguydhrubo.aira.browser.PageBookmark
import com.ganguydhrubo.aira.browser.FindState
import com.ganguydhrubo.aira.browser.RecentItem
import com.ganguydhrubo.aira.browser.RecentPage
import com.ganguydhrubo.aira.browser.SearchEngine
import com.ganguydhrubo.aira.browser.SiteLook
import com.ganguydhrubo.aira.browser.SiteLooks
import com.ganguydhrubo.aira.browser.StartPageModel
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.voice.ui.nameOf

/** The sidebar "Browser" entry; the start page's sections (search, favorites, organise, recently opened), the web page's top bar and toolbar, the "More" sheet, and the "Sign in for Aira" banner. */
@RunWith(AndroidJUnit4::class)
class BrowserScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val looks = mapOf("shop.example.com" to SiteLook("Shopping", 3, null), "example.org" to SiteLook("News", 3, null))
    private val face = { host: String -> SiteLooks.faceOf(host, looks) { null } }
    private val sites = listOf(FavoriteSite("shop.example.com", true), FavoriteSite("news.example.org", false))
    private val recent = StartPageModel.recentRows(
        listOf(
            RecentPage(AddressInput.search("weekend plans"), "", 3_000),
            RecentPage("https://docs.example.net/guide", "User guide", 2_000),
        ),
        nameOf = { face(it).name },
    )

    private fun start() {
        compose.setContent {
            AiraTheme {
                BrowserStart(
                    sites, recent, face,
                    onBack = { calls += "back" },
                    onSubmit = { calls += "submit $it" },
                    onOpenUrl = { calls += "open $it" },
                    onOpenSite = { calls += "site ${it.host}" },
                    onRemoveSite = { calls += "remove ${it.host}" },
                    onAddHint = { calls += "add" },
                    tabsCount = 2,
                    onMenu = { calls += "menu" },
                    onHistory = { calls += "history" },
                    now = 3_000,
                )
            }
        }
    }

    @Test
    fun startPageShowsSearchSitesAndRecent() {
        start()
        compose.onNodeWithText(BROWSER_SEARCH_HINT).assertIsDisplayed()
        compose.onNodeWithText(tr(R.string.browser_engine_note, SearchEngine.Bing.displayName)).assertIsDisplayed()
        compose.onNodeWithText("Favorites").assertIsDisplayed()
        compose.onNodeWithText(BROWSER_LOGIN_LEGEND).assertIsDisplayed()
        compose.onAllNodesWithTag("browser-site-logged-in", useUnmergedTree = true).fetchSemanticsNodes().let { assertEquals(1, it.size) }
        compose.onNodeWithText("Recently opened").assertIsDisplayed()
        compose.onNodeWithText("Search: weekend plans").assertIsDisplayed()
        compose.onNodeWithText("User guide").performClick()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("Add").performClick()
        assertEquals(listOf("open https://docs.example.net/guide", "history", "add"), calls)
    }

    @Test
    fun engineNoteOpensTheEnginePicker() {
        start()
        compose.onNodeWithTag("browser-engine").performClick()
        compose.onNodeWithTag("browser-engine-picker").assertIsDisplayed()
        compose.onNodeWithText("Google").assertIsDisplayed()
    }

    @Test
    fun typingShowsSuggestions() {
        start()
        compose.onNodeWithTag("browser-search").performTextInput("weekend")
        compose.onNodeWithTag("browser-suggestions").assertIsDisplayed()
        compose.onNodeWithText("Search “weekend”").assertIsDisplayed()
        compose.onNodeWithText("Search: weekend plans").performClick()
        assertEquals(listOf("open ${AddressInput.search("weekend plans")}"), calls)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun keyboardGoAndEnterSubmitTheSearch() {
        start()
        compose.onNodeWithTag("browser-search").performTextInput("weather")
        compose.onNodeWithTag("browser-search").performImeAction()
        compose.onNodeWithTag("browser-search").performTextInput("forecast")
        compose.onNodeWithTag("browser-search").performKeyInput { pressKey(Key.Enter) }
        assertEquals(listOf("submit weather", "submit forecast"), calls)
    }

    @Test
    fun editModeRemovesAndFinishes() {
        start()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Edit favorites").assertIsDisplayed()
        compose.onNodeWithContentDescription("Remove Shopping", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Browser").assertIsDisplayed()
        assertEquals("remove shop.example.com", calls.first())
    }

    @Test
    fun longPressEntersEditMode() {
        start()
        compose.onAllNodesWithTag("browser-sites")[0].performTouchInput { longClick(center.copy(x = width / 8f, y = 40f)) }
        compose.onNodeWithText("Edit favorites").assertIsDisplayed()
    }

    @Test
    fun pageBarAndToolbar() {
        val page = BrowserPage("https://shop.example.com/", "Shopping", 40, loading = true, canBack = false, canForward = false, desktop = true)
        compose.setContent {
            AiraTheme {
                Column {
                    BrowserPageBar(page, face("shop.example.com"), onClose = { calls += "close" }, onSubmit = {}, onReload = {}, onStop = { calls += "stop" })
                    BrowserToolbar(page, onBackPage = {}, onForward = {}, onHome = { calls += "home" }, onShare = { calls += "share" }, onMore = { calls += "more" })
                }
            }
        }
        compose.onNodeWithText(BROWSER_DESKTOP_TAG).assertIsDisplayed()
        compose.onNodeWithTag("browser-progress").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Stop").performClick()
        compose.onNodeWithContentDescription("Start page").performClick()
        compose.onNodeWithContentDescription("Share").performClick()
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithTag("browser-address-pill").performClick()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        assertEquals(listOf("stop", "home", "share", "more"), calls)
    }

    @Test
    fun moreSheetOffersSiteActions() {
        compose.setContent {
            AiraTheme {
                BrowserMoreSheet(
                    face("shop.example.com"), "shop.example.com", favorite = false, desktop = false,
                    onDismiss = { calls += "dismiss" }, onReload = {}, onCopy = { calls += "copy" }, onOpenOutside = {},
                    onToggleFavorite = { calls += "fav" }, onToggleDesktop = { calls += "desktop" },
                )
            }
        }
        compose.onNodeWithText("Copy link").assertIsDisplayed()
        compose.onNodeWithText("Open in another browser").assertIsDisplayed()
        compose.onNodeWithText("Add to favorites").assertIsDisplayed()
        compose.onNodeWithText("This site will use the desktop version next time too").assertIsDisplayed()
        compose.onNodeWithText("Switch to desktop version").performClick()
        assertEquals(listOf("dismiss", "desktop"), calls)
    }

    @Test
    fun bookmarksSheetOpensInEditModeAndRemoves() {
        val items = listOf(PageBookmark("https://shop.example.com/item/1", "Shopping page", 1_000))
        compose.setContent {
            AiraTheme {
                BookmarksSheet(
                    items, face,
                    onDismiss = {}, onOpen = { calls += "open ${it.url}" },
                    onRemove = { calls += "remove ${it.url}" }, onRename = { _, _ -> },
                )
            }
        }
        compose.onNodeWithText("Shopping page").assertIsDisplayed()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithContentDescription("Remove Shopping page", useUnmergedTree = true).performClick()
        assertEquals(listOf("remove https://shop.example.com/item/1"), calls)
    }

    @Test
    fun tabsSheetSelectsClosesAndOpensNew() {
        compose.setContent {
            AiraTheme {
                TabsSheet(
                    listOf(BrowserTab("t1", "A", "https://a.example.com/", "a.example.com", active = true)),
                    onDismiss = {}, onSelect = { calls += "select $it" }, onClose = { calls += "close $it" }, onNew = { calls += "new" },
                )
            }
        }
        compose.onNodeWithText("A").performClick()
        compose.onNodeWithContentDescription("Close tab", useUnmergedTree = true).performClick()
        compose.onNodeWithText("New tab").performClick()
        assertEquals(listOf("select t1", "close t1", "new"), calls)
    }

    @Test
    fun historySheetRemovesInEditMode() {
        val pages = listOf(RecentItem("https://a.example.com/", "A", "a.example.com", null, false, 1_000))
        compose.setContent {
            AiraTheme {
                HistorySheet(
                    pages, now = 2_000, onDismiss = {}, onOpen = { calls += "open ${it.url}" },
                    onRemove = { calls += "remove ${it.url}" }, onClear = { calls += "clear" },
                )
            }
        }
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithContentDescription("Remove A", useUnmergedTree = true).performClick()
        assertEquals(listOf("remove https://a.example.com/"), calls)
    }

    @Test
    fun clearDataSheetClearsTheSelectedKinds() {
        compose.setContent { AiraTheme { ClearDataSheet({}) { h, s, c -> calls += "clear $h $s $c" } } }
        compose.onNodeWithText("Clear").performClick()
        assertEquals(listOf("clear true true true"), calls)
    }

    @Test
    fun findBarShowsTheCurrentMatch() {
        compose.setContent { AiraTheme { BrowserFindBar(FindState(active = true, query = "a", matches = 3, index = 2), {}, {}, {}, {}) } }
        compose.onNodeWithText("2/3").assertIsDisplayed()
    }

    @Test
    fun loginBannerConfirms() {
        compose.setContent { AiraTheme { LoginBanner(desktop = true, onDone = { calls += "done" }) } }
        compose.onNodeWithTag("browser-login-banner").assertIsDisplayed()
        compose.onNodeWithText(BROWSER_LOGIN_DONE).performClick()
        assertEquals(listOf("done"), calls)
    }

    @Test
    fun siteTileFallsBackToInitial() {
        compose.setContent { AiraTheme { SiteTile(face("news.example.org"), 54.dp, RoundedCornerShape(16.dp), AiraType.Title) } }
        compose.onNodeWithText("N").assertIsDisplayed()
    }
}
