package com.ganguydhrubo.aira.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SiteLooksTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_000L

    private fun store() = SiteLooks(tmp.root, clock = { now })

    @Test
    fun fallbackNameDropsWwwSubdomainsAndSuffix() {
        assertEquals("example", SiteNames.fallback("www.example.com"))
        assertEquals("example", SiteNames.fallback("shop.example.com"))
        assertEquals("example", SiteNames.fallback("mail.example.com.cn"))
        assertEquals("localhost", SiteNames.fallback("localhost"))
        assertEquals("192.168.1.1", SiteNames.fallback("192.168.1.1"))
    }

    @Test
    fun initialIsFirstCharacterUppercased() {
        assertEquals("E", SiteNames.initial("example"))
        assertEquals("S", SiteNames.initial("Shopping"))
        assertEquals("?", SiteNames.initial(" "))
    }

    @Test
    fun tileColorIsStablePerHostAndFromThePalette() {
        val a = SiteTiles.color("shop.example.com")
        assertEquals(a, SiteTiles.color("shop.example.com"))
        assertEquals(SiteTiles.color("example.com"), SiteTiles.color("www.example.com"))
        assertTrue(a in SiteTiles.PALETTE)
        // Different host names are generally spread over different colours
        val colors = (1..40).map { SiteTiles.color("site$it.example.com") }.toSet()
        assertTrue(colors.size >= 6)
    }

    @Test
    fun pickPrefersDeclaredNameThenTitlePart() {
        assertEquals("Shopping" to SiteNames.RANK_DECLARED, SiteNames.pick("Shopping", "Whatever - other", false))
        assertEquals("Shopping" to SiteNames.RANK_HOME_TITLE, SiteNames.pick(null, "Shopping - good things are all here", true))
        assertEquals("Shopping" to SiteNames.RANK_DECLARED, SiteNames.pick("Shopping", "Sign in - Shopping", false))
        assertEquals("12306-Railway" to SiteNames.RANK_HOME_TITLE, SiteNames.pick(null, "12306-Railway", true))
        assertNull(SiteNames.pick(null, "  ", true))
        assertEquals(SiteNames.MAX_LEN, SiteNames.pick("ABCDEFGHIJKLMN", null, true)!!.first.length)
    }

    @Test
    fun otherPagesTitlesDoNotNameTheSite() {
        // On a sign-in or article page, which part of the title is the site name is uncertain: no name is made
        assertNull(SiteNames.pick(null, "Example - Unified sign-in", false))
        assertNull(SiteNames.pick(" ", "Fresh mint toothpaste | Shopping", false))
        // The same title on the home page takes the first part
        assertEquals("Example" to SiteNames.RANK_HOME_TITLE, SiteNames.pick(null, "Example - Unified sign-in", true))
    }

    @Test
    fun namesFromOtherPagesTitlesSavedEarlierAreDropped() {
        tmp.root.resolve("browser_sites.json").writeText(
            """{"example.com":{"name":"Unified sign-in","rank":1,"iconAt":5},"shop.example.com":{"name":"Shopping","rank":2}}""",
        )
        val s = store()
        assertEquals(SiteLook(null, 0, 5), s.entries.value["example.com"])
        assertEquals("example", s.face("m.example.com").name)
        assertEquals("Shopping", s.face("shop.example.com").name)
        // The home page's name is filled in
        s.named("example.com", "Example", SiteNames.RANK_HOME_TITLE)
        assertEquals("Example", s.face("m.example.com").name)
    }

    @Test
    fun homePageIsRootPath() {
        assertTrue(SiteNames.isHomePage("https://example.com"))
        assertTrue(SiteNames.isHomePage("https://example.com/?from=x"))
        assertEquals(false, SiteNames.isHomePage("https://example.com/a"))
    }

    @Test
    fun parseReadsTheScriptResult() {
        assertEquals("Shopping" to "Home", SiteNames.parse("\"{\\\"site\\\":\\\"Shopping\\\",\\\"title\\\":\\\"Home\\\"}\""))
        assertEquals(null to "Home", SiteNames.parse("\"{\\\"site\\\":\\\"\\\",\\\"title\\\":\\\"Home\\\"}\""))
        assertNull(SiteNames.parse("null"))
        assertNull(SiteNames.parse(null))
    }

    @Test
    fun namesKeepTheMostReliableAndReachTheRegistrableDomain() {
        val s = store()
        s.named("shop.example.com", "Shopping channel", SiteNames.RANK_HOME_TITLE)
        assertEquals("Shopping channel", s.face("shop.example.com").name)
        assertEquals("Shopping channel", s.face("m.example.com").name)
        s.named("example.com", "Shopping", SiteNames.RANK_DECLARED)
        // The home page title of another subdomain does not take the more reliable name on the registrable domain
        s.named("m.example.com", "Mobile", SiteNames.RANK_HOME_TITLE)
        assertEquals("Shopping", s.face("example.com").name)
        assertEquals("Mobile", s.face("m.example.com").name)
        // The host name itself: replaced if no worse than before
        s.named("shop.example.com", "Shopping mall", SiteNames.RANK_DECLARED)
        s.named("shop.example.com", "Home title", SiteNames.RANK_HOME_TITLE)
        assertEquals("Shopping mall", s.face("shop.example.com").name)
        // It was saved
        assertEquals(s.entries.value, store().entries.value)
    }

    @Test
    fun faceFallsBackWhenNothingKnown() {
        val f = store().face("news.example.org")
        assertEquals("example", f.name)
        assertEquals("E", f.initial)
        assertEquals(SiteTiles.color("news.example.org"), f.color)
        assertNull(f.icon)
    }

    @Test
    fun iconsGoToHostAndToRegistrableOnlyWhenMissing() {
        val s = store()
        assertEquals(listOf("m.example.com", "example.com"), s.iconTargets("m.example.com"))
        s.iconFile("m.example.com").apply { parentFile?.mkdirs(); writeText("x") }
        s.iconSaved("m.example.com")
        s.iconSaved("example.com")
        assertEquals(listOf("shop.example.com"), s.iconTargets("shop.example.com"))
        // Just saved: not saved again, and saved again after a while
        assertEquals(emptyList<String>(), s.iconTargets("example.com"))
        assertEquals(emptyList<String>(), s.iconTargets("m.example.com"))
        // A subdomain with no icon of its own uses that of the registrable domain
        val f = s.face("shop.example.com")
        assertEquals(s.iconFile("example.com"), f.icon)
        assertEquals(1_000L, f.iconAtMs)
        now = 1_000L + SiteLooks.ICON_REFRESH_MS
        assertEquals(listOf("m.example.com"), s.iconTargets("m.example.com"))
        s.iconSaved("shop.example.com")
        assertEquals(s.iconFile("shop.example.com"), s.face("shop.example.com").icon)
        assertNotEquals(f.iconAtMs, s.face("shop.example.com").iconAtMs)
    }

    @Test
    fun corruptFileStartsEmpty() {
        tmp.root.resolve("browser_sites.json").writeText("{not json")
        assertEquals(emptyMap<String, SiteLook>(), store().entries.value)
    }
}
