package com.ganguydhrubo.aira.core.learn.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

fun entry(name: String, display: String = name, packages: List<String> = emptyList(), domains: List<String> = emptyList(), body: String? = "body $name") =
    KnowledgeEntry(name, display, Surface.Android, packages, domains, emptyList(), null, "", body)

class ChannelAdvisorTest {
    private val shop = entry("shop", "Example Shop", listOf("com.example.shop"), listOf("www.shop.example.com"))
    private val skills = testCatalog(appMd("shop", listOf("com.example.shop"), sites = listOf("shop.example.com")), siteMd("shop.example.com", apps = listOf("shop")))

    @Test fun bothRoutesListed() {
        assertEquals(
            "Available channels: Example Shop — app: installed (com.example.shop), known way to do it in the app; web: shop.example.com, known way to do it on the web",
            ChannelAdvisor.line(listOf(shop), skills, ChannelFacts(setOf("com.example.shop"), emptySet(), true)),
        )
        // With no web way, only the domain is given
        assertEquals(
            "Available channels: Example Shop — app: installed (com.example.shop); web: shop.example.com",
            ChannelAdvisor.line(listOf(shop), testCatalog(), ChannelFacts(setOf("com.example.shop"), emptySet(), true)),
        )
    }

    @Test fun appEntryBringsItsLinkedSite() {
        // The app entry only has the package name, and the linked site name is the main domain; the other site entry falls under the same service
        val app = entry("shop", "Example Shop", listOf("com.example.shop")).copy(related = listOf("shop.example.com"))
        val site = entry("shop.example.com", "Example Shop", domains = listOf("shop.example.com")).copy(surface = Surface.Web, related = listOf("shop"))
        assertEquals(
            "Available channels: Example Shop — app: installed (com.example.shop), known way to do it in the app; web: shop.example.com, known way to do it on the web",
            ChannelAdvisor.line(listOf(app, site), skills, ChannelFacts(setOf("com.example.shop"), emptySet(), true)),
        )
        assertEquals("Available channels: Example Shop — web: shop.example.com, known way to do it on the web",
            ChannelAdvisor.line(listOf(site.copy(related = emptyList())), skills, ChannelFacts(emptySet(), emptySet(), true)))
    }

    @Test fun notInstalledSaysSo() {
        val l = ChannelAdvisor.line(listOf(shop), skills, ChannelFacts(emptySet(), emptySet(), true))!!
        assertTrue(l, "app: not installed" in l)
        assertFalse(l, "app: installed" in l)
    }

    @Test fun webUnavailableOmitsWeb() {
        assertEquals("Available channels: Example Shop — app: installed (com.example.shop), known way to do it in the app",
            ChannelAdvisor.line(listOf(shop), skills, ChannelFacts(setOf("com.example.shop"), emptySet(), false)))
        // A web-only entry has nothing to say when the browser is unavailable
        assertNull(ChannelAdvisor.line(listOf(entry("web", domains = listOf("example.com"))), skills, ChannelFacts(emptySet(), emptySet(), false)))
    }

    @Test fun loggedInMarked() {
        val l = ChannelAdvisor.line(listOf(shop), skills, ChannelFacts(emptySet(), setOf("m.shop.example.com"), true))!!
        assertTrue(l, l.endsWith("web: shop.example.com, known way to do it on the web, signed in within Aira (m.shop.example.com)"))
        val other = ChannelAdvisor.line(listOf(shop), skills, ChannelFacts(emptySet(), setOf("example.com"), true))!!
        assertFalse(other, "signed in" in other)
    }

    @Test fun challengedMarked() {
        val l = ChannelAdvisor.line(listOf(shop), skills, ChannelFacts(emptySet(), emptySet(), true, challengedSites = setOf("www.shop.example.com")))!!
        assertTrue(l, l.endsWith("web: shop.example.com, known way to do it on the web, recently hit a verification or block here (www.shop.example.com); the user can clear this site's data in settings"))
        val other = ChannelAdvisor.line(listOf(shop), skills, ChannelFacts(emptySet(), emptySet(), true, challengedSites = setOf("example.com")))!!
        assertFalse(other, "block" in other)
    }

    @Test fun cappedToFirstChannels() {
        val many = (1..6).map { entry("s$it", "Site $it", domains = listOf("s$it.example.com")) }
        val l = ChannelAdvisor.line(many, skills, ChannelFacts(emptySet(), emptySet(), true))!!
        assertEquals(3, l.split(" | ").size)
        assertTrue(l, l.startsWith("Available channels: Site 1 — ")); assertFalse(l, "Site 4" in l)
    }

    @Test fun noEntriesNoLine() {
        assertNull(ChannelAdvisor.line(emptyList(), skills, ChannelFacts(emptySet(), emptySet(), true)))
        assertNull(ChannelAdvisor.line(listOf(entry("bare")), skills, ChannelFacts(emptySet(), emptySet(), true)))
    }
}
