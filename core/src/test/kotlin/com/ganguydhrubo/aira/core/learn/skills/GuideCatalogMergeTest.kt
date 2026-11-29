package com.ganguydhrubo.aira.core.learn.skills

import com.ganguydhrubo.aira.core.learn.knowledge.PERSONAL_KIND
import com.ganguydhrubo.aira.core.learn.knowledge.RECOMMEND_MIN_SCORE
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.knowledge.GuideView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideCatalogMergeTest {
    private val bundled = GuideCatalog.loadBundled()
    private fun merged(vararg s: PersonalSkill) = GuideCatalog.withPersonal(bundled, InMemoryPersonalSkills(*s))

    @Test fun personalOverridesBundled() {
        val c = merged(personalSkill("youtube", body = "## Entry\nmy YouTube way", display = "My YouTube"))
        val youtubes = c.items.filter { it.name == "youtube" }
        assertEquals(listOf(PERSONAL_KIND), youtubes.map { it.kind })
        val v = c.view("youtube") as GuideView.Found
        assertEquals(PERSONAL_KIND, v.info.kind)
        assertEquals("## Entry\nmy YouTube way", v.content)
        assertTrue(c.view("personal:youtube") is GuideView.Found)
        assertEquals("skill_not_found", (c.view("app:youtube") as GuideView.Failed).error)
        // Other built-in skills are not affected
        assertTrue(c.view("app:telegram") is GuideView.Found)
        assertEquals(bundled.items.size, c.items.size)
    }

    @Test fun invalidPersonalFailsLoudly() {
        val broken = PersonalSkill("youtube", "garbled text without a header", SkillStatus.active, null, null, 0L, emptyList())
        val c = merged(broken)
        assertEquals("personal_skill_invalid", (c.view("youtube") as GuideView.Failed).error)
        assertNull(c.fullText(c.items.first { it.name == "youtube" }))
        // A name that does not match, or an empty body, also counts as broken
        assertEquals("personal_skill_invalid", (merged(personalSkill("youtube").copy(name = "youtube2")).view("youtube2") as GuideView.Failed).error)
        assertEquals("personal_skill_invalid", (merged(personalSkill("my-x", body = "  ")).view("my-x") as GuideView.Failed).error)
    }

    @Test fun pendingAndSuspendedHidden() {
        val store = InMemoryPersonalSkills(personalSkill("youtube", status = SkillStatus.suspended), personalSkill("my-trip"))
        store.putPending("d1", personalSkill("my-draft"))
        val c = GuideCatalog.withPersonal(bundled, store)
        assertTrue(c.find("my-draft").isEmpty())
        assertEquals("skill_not_found", (c.view("my-draft") as GuideView.Failed).error)
        // A suspended personal skill does not replace the built-in one
        assertEquals(listOf("app"), c.items.filter { it.name == "youtube" }.map { it.kind })
        assertEquals(listOf("my-trip"), c.find("my-trip").map { it.name })
        // Visible at once after being accepted
        store.approve("d1")
        assertEquals(listOf("my-draft"), c.find("my-draft").map { it.name })
    }

    @Test fun minScoreFilters() {
        val c = merged(personalSkill("family-msg", description = "Send messages to family"))
        assertEquals(listOf("family-msg"), c.find("messages", kind = PERSONAL_KIND).map { it.name })
        assertTrue(c.find("messages", kind = PERSONAL_KIND, minScore = RECOMMEND_MIN_SCORE).isEmpty())
        // The display name/alias appearing in a whole-sentence goal: counts as a partial match
        assertTrue("youtube" in c.find("use YouTube to find a video about the route to the office", minScore = RECOMMEND_MIN_SCORE).map { it.name })
        assertFalse(bundled.find("help me check what the weather will be like tomorrow", minScore = RECOMMEND_MIN_SCORE).any { it.name == "youtube" })
    }
}
