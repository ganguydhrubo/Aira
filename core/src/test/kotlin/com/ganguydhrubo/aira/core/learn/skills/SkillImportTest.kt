package com.ganguydhrubo.aira.core.learn.skills

import com.ganguydhrubo.aira.core.assembly.knownToolNames
import com.ganguydhrubo.aira.core.learn.knowledge.FrontMatter
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A SKILL.md shared by someone else goes to the awaiting-acceptance list (#165): source, validation, built-in names, same-name updates, existing drafts. */
class SkillImportTest {
    private val builtin = GuideCatalog.loadBundled().items.map { it.name }.toSet()

    private fun md(name: String = "meeting-notes", extra: String = "", steps: String = "1. Extract decisions, owners and deadlines\n2. Group the to-dos by topic") = """
        |---
        |name: $name
        |display: Meeting notes
        |description: Turn meeting records into decisions and to-dos
        |$extra---
        |## Entry
        |Open a meeting record.
        |## Steps
        |$steps
        |## Common mistakes
        |Decisions and to-dos must be organised separately.
        |## Done when
        |The notes contain clear decisions, owners and to-dos.
        |## When to stop and hand over
        |Hand over to the user for confirmation when the content is unclear.
        |""".trimMargin()

    private fun prepare(raw: String, store: PersonalSkills = InMemoryPersonalSkills()) =
        SkillImport.prepare(raw, store, builtin, knownToolNames(), scriptTool = null, id = "imp1", now = 42L)

    @Test fun becomesAPendingDraftMarkedImported() {
        val r = prepare(md()) as SkillImport.Result.Ready
        assertEquals("imp1", r.id)
        assertEquals(SkillStatus.pending, r.skill.status)
        assertTrue(r.skill.imported)
        assertNull(r.skill.learnedFrom)
        assertNull(r.skill.replacesDraftOf)
        assertEquals(PersonalSkill.SOURCE_IMPORTED, FrontMatter.parse(r.skill.markdown).first["source"])
    }

    @Test fun localFieldsFromTheSenderAreDropped() {
        // Duplicated fields, or ones with whitespace, that are local to the device must not stay either: the source is written only by the code
        val raw = md(extra = "source: user\nsource: learned\nlearned_from: run-42\nlearned_from : run-43\nupdates: other-skill\nupdates : another-skill\n")
        val result = (prepare(raw) as SkillImport.Result.Ready).skill
        val meta = FrontMatter.parse(result.markdown).first
        assertEquals(PersonalSkill.SOURCE_IMPORTED, meta["source"])
        assertNull(meta["learned_from"])
        assertNull(meta["updates"])
        assertEquals(1, result.markdown.lines().count { it.substringBefore(':').trim() == "source" })
    }

    @Test fun fencedAndCrlfTextIsAccepted() {
        val raw = "```markdown\n" + md().replace("\n", "\r\n") + "\n```"
        assertTrue(prepare(raw) is SkillImport.Result.Ready)
    }

    @Test fun sameChecksAsLearnedDrafts() {
        assertEquals(SkillImport.Result.Rejected("missing_section"), prepare(md().substringBefore("## Common mistakes")))
        assertEquals(SkillImport.Result.Rejected("invalid_name"), prepare(md(name = "Meeting Notes")))
        assertEquals(SkillImport.Result.Rejected("unknown_tool"), prepare(md(steps = "1. Call `missing_tool` to organise the records")))
        assertEquals(SkillImport.Result.Rejected("too_long"), prepare(md(steps = "1. " + "x".repeat(SkillDrafter.MAX_CHARS * 2))))
    }

    @Test fun builtinNamesAreRefused() {
        val name = builtin.first()
        assertEquals(SkillImport.Result.Rejected("builtin_name"), prepare(md(name = name)))
    }

    @Test fun sameNameAsMySkillBecomesAnUpdateDraft() {
        val mine = personalSkill("meeting-notes")
        val r = prepare(md(), InMemoryPersonalSkills(mine)) as SkillImport.Result.Ready
        assertEquals("meeting-notes", r.skill.replacesDraftOf)
        assertEquals(PersonalSkills.fingerprint(mine.markdown), r.skill.baseHash)
    }

    @Test fun refusedWhileADraftWithThatNameWaits() {
        val store = InMemoryPersonalSkills().apply { putPending("d1", personalSkill("meeting-notes", status = SkillStatus.pending)) }
        assertEquals(SkillImport.Result.Rejected("draft_pending"), prepare(md(), store))
    }

    @Test fun refusedWhileAnUpdateForThatSkillWaits() {
        val store = InMemoryPersonalSkills().apply {
            putPending("d1", personalSkill("other-notes", status = SkillStatus.pending).copy(replacesDraftOf = "meeting-notes"))
        }
        assertEquals(SkillImport.Result.Rejected("draft_pending"), prepare(md(), store))
    }

    @Test fun shareableDropsLocalFieldsOnly() {
        val shared = SkillImport.shareable(md(extra = "source: user\nsource: learned\nlearned_from: run-42\nlearned_from : run-43\n"))
        val meta = FrontMatter.parse(shared).first
        assertNull(meta["source"])
        assertNull(meta["learned_from"])
        assertEquals("meeting-notes", meta["name"])
        assertTrue(shared, "## Steps" in shared)
        assertFalse(shared, "\r" in shared)
    }

    @Test fun importedSkillGoesBackToTrialWhenRestored() {
        val s = (prepare(md()) as SkillImport.Result.Ready).skill.copy(status = SkillStatus.suspended)
        assertEquals(SkillStatus.trial, s.restoredStatus())
    }
}
