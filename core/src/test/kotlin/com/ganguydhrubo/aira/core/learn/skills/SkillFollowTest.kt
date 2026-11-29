package com.ganguydhrubo.aira.core.learn.skills

import com.ganguydhrubo.aira.core.assembly.knownTools
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.knowledge.SkillPlaces
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.run.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** It only counts if the skill was followed; when places are declared, there must be a successful action that happened in that place. */
class SkillFollowTest {
    private val tools = knownTools()
    private fun read(name: String, at: Long) = RunEvent.SkillUsed(at, name, "viewed")
    private fun act(at: Long, tool: String = "phone_tap", ok: Boolean = true) =
        RunEvent.ToolResult(at, 1, tool, if (ok) """{"ok":true}""" else """{"ok":false}""", ok, null)
    private fun saw(at: Long, place: Place) = RunEvent.Observed(at, 1, "Screen", place = place)
    private fun followed(events: List<RunEvent>, places: Map<String, SkillPlaces> = emptyMap()) =
        SkillFollow.followed(events, events.filterIsInstance<RunEvent.SkillUsed>(), tools) { places[it] }

    @Test fun readThenActedCountsWhenNoAppsAreDeclared() {
        assertEquals(setOf("s"), followed(listOf(read("s", 10), act(20))))
    }

    @Test fun readingAfterTheWorkOrOnlyFailedActionsDoNotCount() {
        assertTrue(followed(listOf(act(5), read("s", 10))).isEmpty())
        assertTrue(followed(listOf(read("s", 10), act(20, ok = false))).isEmpty())
        // Reading the screen or looking up a skill is not acting
        assertTrue(followed(listOf(read("s", 10), act(20, tool = "phone_observe"), act(21, tool = "skill_read"))).isEmpty())
    }

    @Test fun actionMustMatchDeclaredAppAfterReading() {
        val telegram = mapOf("s" to SkillPlaces(packages = setOf("org.telegram.messenger")))
        val inTelegram = act(20).copy(resultJson = """{"ok":true,"actionApp":"org.telegram.messenger"}""")
        assertEquals(setOf("s"), followed(listOf(read("s", 10), inTelegram), telegram))
        assertTrue(followed(listOf(read("s", 10), act(20), saw(21, Place.app("org.telegram.messenger"))), telegram).isEmpty())
        // Telegram was entered before the skill was read, and after reading the action happens elsewhere
        assertTrue(followed(listOf(saw(5, Place.app("org.telegram.messenger")), read("s", 10), act(20)), telegram).isEmpty())
    }

    @Test fun visitingSkillAppDoesNotAttributeAnActionInAnotherApp() {
        val telegram = mapOf("s" to SkillPlaces(packages = setOf("org.telegram.messenger")))
        val unrelated = act(20).copy(resultJson = """{"ok":true,"screen":{"currentApp":"com.android.settings"}}""")
        assertTrue(followed(listOf(read("s", 10), saw(15, Place.app("org.telegram.messenger")), unrelated), telegram).isEmpty())
    }

    @Test fun declaredSiteMatchesSubdomainsAndPages() {
        val bili = mapOf("s" to SkillPlaces(domains = setOf("youtube.com")))
        val page = act(20, "web_navigate").copy(resultJson = """{"ok":true,"url":"https://m.youtube.com/video/1"}""")
        assertEquals(setOf("s"), followed(listOf(read("s", 10), page), bili))
        val unrelated = page.copy(resultJson = """{"ok":true,"url":"https://notyoutube.com/video/1"}""")
        assertTrue(followed(listOf(read("s", 10), unrelated), bili).isEmpty())
    }

    @Test fun eachSkillIsJudgedOnItsOwn() {
        val places = mapOf("wx" to SkillPlaces(packages = setOf("org.telegram.messenger")), "dy" to SkillPlaces(packages = setOf("com.ss.android.ugc.aweme")))
        val tap = act(20).copy(resultJson = """{"ok":true,"actionApp":"org.telegram.messenger","screen":{"currentApp":"com.ss.android.ugc.aweme"}}""")
        val events = listOf(read("dy", 10), read("wx", 11), tap)
        assertEquals(setOf("wx"), followed(events, places))
    }

    // When not a single character of the interface can be read there is no screen-read record: the currentApp / currentSite reported in the call result still counts as having visited
    @Test fun currentAppInToolResultsCountsAsVisiting() {
        val telegram = mapOf("s" to SkillPlaces(packages = setOf("org.telegram.messenger")))
        val result = RunEvent.ToolResult(20, 1, "phone_tap", """{"ok":true,"screen":{"currentApp":"org.telegram.messenger","full":false}}""", true, null)
        assertEquals(setOf("s"), followed(listOf(read("s", 10), result), telegram))
        val bili = mapOf("s" to SkillPlaces(domains = setOf("youtube.com")))
        val page = RunEvent.ToolResult(20, 1, "web_navigate", """{"ok":true,"currentSite":"m.youtube.com"}""", true, null)
        assertEquals(setOf("s"), followed(listOf(read("s", 10), page), bili))
        // Results from before the skill was read do not count
        assertTrue(followed(listOf(result.copy(atMs = 5), read("s", 10), act(20)), telegram).isEmpty())
    }

    // The skill header may have a knowledge name, an alias or a display name (hand-written), or a package name (self-learned): whatever is recognised is turned into a package name or domain
    @Test fun catalogResolvesKnowledgeNamesAliasesAndKeepsRawPackages() {
        val skills = InMemoryPersonalSkills(
            personalSkill("by-name", extraMeta = "apps: [\"telegram\"]\nsites: [\"youtube.com\"]\n"),
            personalSkill("by-alias", extraMeta = "apps: [\"Telegram\", \"TG\"]\n"),
            personalSkill("by-package", extraMeta = "apps: [com.example.app]\n"),
            personalSkill("unknown", extraMeta = "apps: [\"A nonexistent app\", \"telegramm\"]\n"),
            personalSkill("plain"),
        )
        val catalog = GuideCatalog.withPersonal(GuideCatalog.loadBundled(), skills)
        val byName = catalog.skillPlaces("by-name")!!
        assertTrue("org.telegram.messenger" in byName.packages)
        assertTrue("youtube.com" in byName.domains)
        assertEquals(setOf("org.telegram.messenger"), catalog.skillPlaces("by-alias")!!.packages)
        assertTrue("com.example.app" in catalog.skillPlaces("by-package")!!.packages)
        // What is not recognised and does not look like a package name does not count as written: otherwise this skill could never be recognised as followed
        assertEquals(false, catalog.skillPlaces("unknown")!!.declared)
        assertEquals(false, catalog.skillPlaces("plain")!!.declared)
        assertNull(catalog.skillPlaces("missing"))
    }

    // Apps and sites registered with each other are counted together: if the skill writes a site and the task works in its app, it also counts as followed
    @Test fun appAndSiteKnowledgeAreLinked() {
        val skills = InMemoryPersonalSkills(personalSkill("bili", extraMeta = "sites: [\"youtube.com\"]\n"))
        val places = GuideCatalog.withPersonal(GuideCatalog.loadBundled(), skills).skillPlaces("bili")!!
        val biliApp = GuideCatalog.loadBundled().rows.first { it.name == "youtube" && it.packages.isNotEmpty() }.packages.first()
        assertTrue(biliApp in places.packages)
        val events = listOf(read("bili", 10), act(20).copy(resultJson = """{"ok":true,"actionApp":"$biliApp"}"""))
        assertEquals(setOf("bili"), SkillFollow.followed(events, events.filterIsInstance<RunEvent.SkillUsed>(), tools) { places })
    }
}
