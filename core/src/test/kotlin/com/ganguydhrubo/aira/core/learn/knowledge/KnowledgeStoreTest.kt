package com.ganguydhrubo.aira.core.learn.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

private fun entry(
    name: String, display: String = name, pkgs: List<String> = emptyList(), domains: List<String> = emptyList(),
    aliases: List<String> = emptyList(), body: String? = "body $name", surface: Surface = Surface.Android,
) = KnowledgeEntry(name, display, surface, pkgs, domains, aliases, null, "", body)

class KnowledgeStoreTest {
    private val bundled by lazy { KnowledgeStore.loadBundled() }

    @Test fun byPackageFindsTelegram() {
        val e = KnowledgeStore(bundled).byPackage("org.telegram.messenger")
        assertNotNull(e); assertEquals("Telegram", e!!.display)
        assertTrue(e.body!!.contains("chat", ignoreCase = true))
    }

    @Test fun userNotesAppendedAndLabelled() {
        val store = KnowledgeStore(bundled, mapOf("telegram" to "my note", "youtube.com" to "site note"))
        val body = store.byPackage("org.telegram.messenger")!!.body!!
        assertTrue(body.startsWith("## What it is"))
        assertTrue(body.endsWith("${KnowledgeStore.NOTES_HEADER}\nmy note"))
        assertTrue(store.byDomain("www.youtube.com")!!.body!!.endsWith("site note"))
        // An entry without a body can still carry only the user's note
        val bare = KnowledgeStore(listOf(entry("a", pkgs = listOf("p.a"), body = null)), mapOf("a" to "x"))
        assertEquals("${KnowledgeStore.NOTES_HEADER}\nx", bare.byPackage("p.a")!!.body)
    }

    @Test fun trialComesOnlyFromLearnedDraft() {
        val bundledA = listOf(entry("a", pkgs = listOf("p.a")))
        assertTrue(!KnowledgeStore(bundledA).byPackage("p.a")!!.trial)
        val trial = KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- draft", trial = true))).byPackage("p.a")!!
        assertTrue(trial.trial)
        assertTrue(trial.body!!.contains("- draft") && trial.body!!.contains("on trial"))
        val verified = KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- verified addition", trial = false))).byPackage("p.a")!!
        assertTrue(!verified.trial && verified.body!!.contains("- verified addition"))
        // Drafting a self-learned addition looks at the built-in body itself, without additions
        assertEquals(KnowledgeStore(bundledA).byPackage("p.a")!!.body, KnowledgeStore(bundledA, learnedNotes = mapOf("a" to LearnedNote("- x", true))).builtIn("a"))
    }

    @Test fun loadNotesReadsAppsAndSites() {
        val dir = Files.createTempDirectory("personal").toFile()
        java.io.File(dir, "apps/telegram").mkdirs(); java.io.File(dir, "apps/telegram/NOTES.md").writeText("  check pinned chats first \n")
        java.io.File(dir, "sites/example.org").mkdirs(); java.io.File(dir, "sites/example.org/NOTES.md").writeText("log in with a QR code")
        java.io.File(dir, "apps/empty").mkdirs(); java.io.File(dir, "apps/empty/NOTES.md").writeText(" ")
        java.io.File(dir, "apps/none").mkdirs()
        assertEquals(mapOf("telegram" to "check pinned chats first", "example.org" to "log in with a QR code"), KnowledgeStore.loadNotes(dir))
        assertTrue(KnowledgeStore.loadNotes(java.io.File(dir, "missing")).isEmpty())
    }

    @Test fun matchTaskByAlias() {
        val hit = KnowledgeStore(bundled).matchTask("send Wang a message on TG")
        assertEquals("telegram", hit.first().name)
    }

    @Test fun matchTaskUsesWordBoundariesForAscii() {
        assertTrue(KnowledgeStore(listOf(entry("mm", aliases = listOf("mm")))).matchTask("run command now").isEmpty())
    }

    @Test fun matchTaskByDomainAndBodyFirst() {
        val store = KnowledgeStore(listOf(
            entry("stub", "Some Site", domains = listOf("example.com"), body = null, surface = Surface.Web),
            entry("full", "Some Site", domains = listOf("example.com"), surface = Surface.Web),
        ))
        assertEquals(listOf("full", "stub"), store.matchTask("open https://www.example.com/a", 5).map { it.name })
    }

    @Test fun packageForDisplayName() {
        val store = KnowledgeStore(bundled)
        assertEquals("com.google.android.youtube", store.packageFor("YouTube"))
        assertEquals("org.telegram.messenger", store.packageFor("Telegram"))
        assertNull(store.packageFor("No Such App"))
    }

    @Test fun appWithoutHandwrittenProfileUsesSkillBody() {
        val e = KnowledgeStore(bundled).byPackage("com.whatsapp")
        assertNotNull(e); assertTrue(e!!.body!!.contains("WhatsApp"))
    }

    @Test fun handwrittenProfileBodyComesFirst() {
        val body = KnowledgeStore(bundled).byPackage("org.telegram.messenger")!!.body!!
        assertTrue(body.startsWith("## What it is"))
        assertTrue(body.contains("## Screens"))
    }

    @Test fun appAndSiteAreCrossLinked() {
        val store = KnowledgeStore(bundled)
        val app = store.byPackage("com.google.android.youtube")!!
        val site = store.byDomain("www.youtube.com")!!
        assertEquals(Surface.Android, app.surface); assertEquals(listOf("youtube.com"), app.related)
        assertEquals(Surface.Web, site.surface); assertEquals(listOf("youtube"), site.related)
        assertEquals("youtube", site.service)
        // Only one entry per service at the start of a task
        assertEquals(1, store.matchTask("watch the trending videos on YouTube", 5).count { it.service == "youtube" })
    }

    @Test fun profileMergesStubAliases() {
        val e = KnowledgeStore(bundled).byPackage("com.google.android.youtube")!!
        assertNotNull(e.body); assertTrue("YT" in e.aliases); assertEquals("android", e.surface.name.lowercase())
    }

    @Test fun genericAndNumericAliasesDoNotOverMatch() {
        val store = KnowledgeStore(bundled)
        assertTrue(store.matchTask("set an alarm for me", 5).none { it.name == "android-settings" })
        assertTrue(store.matchTask("pay 58 rupees", 5).isEmpty())
        assertEquals("youtube", store.matchTask("open YouTube").first().name)
        assertTrue(store.matchTask("open Settings and report the Android version", 5).any { it.name == "android-settings" })
    }

    @Test fun brandWordFollowedByAnotherAppNameDoesNotPickTheBrandsShopDoc() {
        val store = KnowledgeStore(bundled + listOf(
            entry("acme.com", "Acme Store", domains = listOf("acme.com"), aliases = listOf("Acme Store", "Acme Site", "Acme"), surface = Surface.Web),
            entry("market", "App Market", pkgs = listOf("com.example.market"), aliases = listOf("App Market")),
        ))
        val goal = "Open the Acme app market, search for \"Netflix\" and tell me the rating"
        // A brand word followed by the name of another app (App Market) means that app, not the brand's store
        assertTrue(store.matchTask(goal, 5).none { it.name == "acme.com" })
        assertTrue(store.matchTask(goal, 5, installed = listOf("com.example.market" to "App Market")).none { it.name == "acme.com" })
        // Naming the store directly still hits as usual
        assertTrue(store.matchTask("How much does a band cost in the Acme Store", 5).any { it.name == "acme.com" })
        assertTrue(store.matchTask("How much is an Acme phone", 5).any { it.name == "acme.com" })
    }

    @Test fun installedLabelsAlsoCountAsAnotherAppName() {
        val store = KnowledgeStore(listOf(entry("brand", "Brandy Store", aliases = listOf("Brandy"), surface = Surface.Web)))
        assertTrue(store.matchTask("Open Brandy Park and take a look", 5).isNotEmpty())
        assertTrue(store.matchTask("Open Brandy Park and take a look", 5, installed = listOf("com.brand.fun" to "Park")).isEmpty())
    }

    @Test fun installedAppsDocsComeFirst() {
        val store = KnowledgeStore(listOf(
            entry("a", "Alpha", pkgs = listOf("p.a"), aliases = listOf("shopping helper alpha")),
            entry("b", "Bee", pkgs = listOf("p.b"), aliases = listOf("bee")),
        ))
        val text = "use bee to compare the prices on shopping helper alpha"
        assertEquals("a", store.matchTask(text, 1).single().name) // the matched word is longer
        assertEquals("b", store.matchTask(text, 1, installed = listOf("p.b" to "Bee")).single().name)
    }

    @Test fun linksComeFromTheIndex() {
        val loader = fixtureLoader(mapOf(appMd("demo", listOf("com.example.app"),
            extra = "links: [\"Scan | someapp://scan\", \"Event page | https://m.example.com/a | com.example.app\"]\n")))
        val e = KnowledgeStore(KnowledgeStore.loadBundled(loader)).byPackage("com.example.app")!!
        assertEquals(listOf(Link("Scan", "someapp://scan"), Link("Event page", "https://m.example.com/a", "com.example.app")), e.links)
        assertEquals("body demo", e.body)
    }

    @Test fun bundledProfilesKeepTheirLinks() {
        // After the built-in profiles and the skill index are merged, the links in the profiles are not lost (an entry without links has an empty list)
        bundled.forEach { e -> e.links.forEach { assertNull(com.ganguydhrubo.aira.core.tool.LinkPolicy.check(null, it.uri, it.packageName)) } }
    }

    @Test fun domainMatchesRespectWordBoundaries() {
        val x = KnowledgeStore(listOf(entry("x", domains = listOf("x.com"))))
        assertTrue(x.matchTask("open https://x.com/home").any { it.name == "x" })
        assertTrue(x.matchTask("compare xx.com and xxx.com").none { it.name == "x" })
        val acme = KnowledgeStore(listOf(entry("acme", domains = listOf("acme.com"))))
        assertTrue(acme.matchTask("look at nacme.com").none { it.name == "acme" })
        assertTrue(acme.matchTask("open https://www.acme.com/question/1").any { it.name == "acme" })
    }
}
