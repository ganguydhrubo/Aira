package com.ganguydhrubo.aira.core.learn.knowledge

import com.ganguydhrubo.aira.core.agent.KNOWLEDGE_BODY_LIMIT
import com.ganguydhrubo.aira.core.agent.TokenEstimate
import com.ganguydhrubo.aira.core.agent.KNOWLEDGE_TRUNCATED_HINT
import com.ganguydhrubo.aira.core.agent.clipKnowledge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.agent.GuideRecommender
import com.ganguydhrubo.aira.core.cap.sandbox.FakeSandbox
import com.ganguydhrubo.aira.core.tool.FakeScreen
import java.io.File
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

/** Knowledge and skills bundled with the app: the build-time validation is run again in the test, and what is read at runtime is checked. */
class BundledKnowledgeTest {
    private val bundled by lazy { KnowledgeStore.loadBundled() }
    private val catalog by lazy { GuideCatalog.loadBundled() }
    private val resources = File("src/main/resources")

    @Test fun bundledTreesPassValidationAndIndexIsCurrent() {
        val r = KnowledgeIndex.build(resources)
        assertTrue(r.errors.joinToString("\n"), r.errors.isEmpty())
        assertEquals(mapOf("app" to 22, "site" to 9, "skill" to 6), r.entries.groupingBy { it.kind }.eachCount())
        // The index on the classpath is the one generated from the current files
        assertEquals(r.entries, catalog.rows)
    }

    @Test fun sitePaceFollowsTheSiteKnowledge() {
        // No bundled site asks for a careful pace any more; unknown sites have no pace either.
        catalog.rows.filter { it.kind == KnowledgeIndex.SITE }.flatMap { it.sites }.forEach { assertEquals(it, null, catalog.sitePace(it)) }
        assertEquals(null, catalog.sitePace("example.com"))
    }

    // An app's pace is looked up from the app knowledge by package name: the built-in apps that limit browsing speed are careful, the others have no setting
    @Test fun appPaceFollowsTheAppKnowledgeByPackage() {
        val careful = listOf("instagram", "tiktok")
        val apps = catalog.rows.filter { it.kind == KnowledgeIndex.APP }
        for (name in careful) {
            val row = apps.single { it.name == name }
            row.packages.forEach { assertEquals(name, "careful", catalog.appPace(it)) }
        }
        apps.filter { it.name !in careful }.flatMap { it.packages }.forEach { assertEquals(it, null, catalog.appPace(it)) }
        assertEquals(null, catalog.appPace("com.example.unknown"))
        // carefulApps is the initial content of the per-app operation pace list in settings: exactly all the package names of these apps
        val carefulPkgs = careful.mapNotNull { n -> apps.singleOrNull { it.name == n } }.flatMap { it.packages }.sorted()
        assertEquals(carefulPkgs, catalog.carefulApps())
    }

    @Test fun everyEntryHasABody() {
        assertEquals(31, bundled.size)
        assertTrue(bundled.all { !it.body.isNullOrBlank() && it.body!!.length <= KnowledgeIndex.BODY_LIMIT })
        assertTrue(bundled.map { it.name }.containsAll(listOf("telegram", "whatsapp", "android-settings", "github.com", "youtube.com", "mail.google.com")))
    }

    @Test fun onlyDocumentsAndManifestListedScripts() {
        val roots = listOf("knowledge/apps", "knowledge/sites", "skills").map { File(resources, it) }
        val others = roots.flatMap { r -> r.walkTopDown().filter { it.isFile && it.extension !in setOf("md", "json") }.toList() }
        assertTrue(others.toString(), others.all { it.parentFile.name == "scripts" && File(it.parentFile, "manifest.json").isFile })
        // No separate .en.md copies are bundled.
        assertTrue(roots.none { r -> r.walkTopDown().any { it.name.endsWith(".en.md") } })
    }

    @Test fun aliasMapsToItsOwnPackage() {
        val store = KnowledgeStore(bundled)
        assertEquals("org.telegram.messenger", store.packageFor("TG"))
        assertEquals("com.whatsapp", store.packageFor("WhatsApp"))
    }

    @Test fun longBodyTruncatedWithHint() {
        // The limit is by token: after clipping, with the truncation note, it does not exceed the limit and is almost fully used
        val clipped = clipKnowledge("x".repeat(KNOWLEDGE_BODY_LIMIT * 5))
        assertTrue(clipped.startsWith("x".repeat(KNOWLEDGE_BODY_LIMIT)))
        assertTrue(clipped.endsWith("\n" + KNOWLEDGE_TRUNCATED_HINT))
        assertTrue("${TokenEstimate.of(clipped)}", TokenEstimate.of(clipped) in KNOWLEDGE_BODY_LIMIT - 5..KNOWLEDGE_BODY_LIMIT)
        assertEquals("short", clipKnowledge("short"))
    }

    @Test fun findSkillsMatchesTaskSkill() {
        val hits = catalog.find("send a message")
        assertTrue(hits.size <= 10)
        assertTrue(hits.any { it.kind == "skill" && it.name == "messaging" })
        assertTrue(catalog.find("Telegram", kind = "app").all { it.kind == "app" })
        assertTrue("telegram" in catalog.items.single { it.kind == "skill" && it.name == "messaging" }.apps)
        assertTrue("youtube.com" in catalog.items.single { it.kind == "skill" && it.name == "info-research" }.sites)
    }

    @Test fun skillViewReturnsAttachment() {
        val v = catalog.view("site:mail.google.com", "references/gmail-search-syntax.md") as GuideView.Found
        assertEquals("references/gmail-search-syntax.md", v.file)
        assertTrue(v.content.isNotBlank() && !v.truncated)
        val app = catalog.view("telegram") as GuideView.Found
        assertEquals("APP.md", app.file)
        assertTrue(app.content.contains("Telegram"))
        assertTrue(app.content.startsWith(UNAVAILABLE_TOOLS_NOTE + "\n"))
        assertFalse(app.content.contains("\n---\n"))
        val site = catalog.view("site:mail.google.com") as GuideView.Found
        assertTrue("references/gmail-search-syntax.md" in site.info.files)
        assertTrue((catalog.view("mail.google.com", "references/gmail-search-syntax.md") as GuideView.Found).content.isNotBlank())
        assertEquals("SKILL.md", (catalog.view("skill:messaging") as GuideView.Found).file)
    }

    @Test fun onlyAppSiteAndSkillKindsAnywhere() {
        assertEquals(setOf("app", "site", "skill"), catalog.rows.map { it.kind }.toSet())
        val defs = toolDispatcher(FakeScreen(), skills = catalog, sandbox = FakeSandbox()).definitions().joinToString("\n")
        val index = File(GuideCatalog::class.java.classLoader.getResource(KnowledgeIndex.RESOURCE)!!.toURI()).readText()
        val lines = GuideRecommender.index(catalog, "send a message and also check the weather").orEmpty()
        for (text in listOf(defs, index, lines)) for (old in listOf("domain:", "domains/", "domain/", "\"domain\"", "device:", "devices/", "\"base\"")) {
            assertFalse("found $old", text.contains(old))
        }
        assertTrue(lines.contains("- skill:"))
        assertTrue(catalog.scriptFiles().keys.all { it.substringBefore('/') in setOf("apps", "sites", "skills") })
    }

    @Test fun skillViewUnknownIsError() {
        assertEquals("skill_not_found", (catalog.view("nope-nothing") as GuideView.Failed).error)
        assertEquals("skill_not_found", (catalog.view("site:telegram") as GuideView.Failed).error)
        assertEquals("file_not_found", (catalog.view("app:telegram", "../x.md") as GuideView.Failed).error)
    }

    @Test fun skillsAreNeverInjectedByTaskMatch() {
        val hit = KnowledgeStore(bundled).matchTask("send a Telegram message for me", 10)
        assertTrue(hit.all { e -> catalog.items.any { it.kind in setOf("app", "site") && it.name == e.name } })
    }


    @Test fun singleAsciiLetterDoesNotMatchEveryName() {
        assertTrue(catalog.find("a").isEmpty())
        assertTrue(catalog.find("z").isEmpty())
        assertTrue(catalog.find("Telegram", kind = "app").any { it.name == "telegram" })
    }
}

