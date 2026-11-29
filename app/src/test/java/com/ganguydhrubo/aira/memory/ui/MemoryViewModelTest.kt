package com.ganguydhrubo.aira.memory.ui

import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.core.learn.memory.MemoryKind
import com.ganguydhrubo.aira.core.learn.memory.MemorySource
import com.ganguydhrubo.aira.settings.MemorySettings
import com.ganguydhrubo.aira.task.memoryStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import com.ganguydhrubo.aira.chat.ui.draft
import com.ganguydhrubo.aira.settings.ui.models.edit

@OptIn(ExperimentalCoroutinesApi::class)
class MemoryViewModelTest {
    @get:Rule val texts = PlainTexts()

    @get:Rule val tmp = TemporaryFolder()
    // The source line shows the date in the device time zone: take noon of that day in the device time zone, so it is October 23 whichever time zone this runs in
    private val said = MemorySource("user_said", "From now on never put coriander in my takeout", "c1", LocalDateTime.of(2025, 10, 23, 12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
    private val store = memoryStore().apply {
        add(MemoryKind.fact, "User lives in Springfield", listOf("home"), MemorySource("manual", atMs = 1)).getOrThrow()
        add(MemoryKind.preference, "User wants no coriander in takeout", listOf("takeout"), said).getOrThrow()
        add(MemoryKind.preference, "User drinks coffee without sugar", listOf("coffee"), said).getOrThrow()
        add(MemoryKind.procedure, "Compare prices before ordering takeout", listOf("takeout"), said).getOrThrow()
    }
    private var wiped = 0
    private val broken = MutableStateFlow<String?>(null)
    private lateinit var settingsFile: File

    private fun TestScope.vm(): MemoryViewModel {
        settingsFile = File(tmp.newFolder(), "memory_settings.json")
        return MemoryViewModel(store, MemorySettings(settingsFile), null, backgroundScope, broken, wipe = { wiped++ }).also { runCurrent() }
    }

    // The one Aira summarised itself: the source states that it is Aira's conclusion and cites the user's request sentence, and does not call it "what you said"
    @Test fun inferredMemoryShowsItWasAirasConclusion() = runTest {
        store.add(MemoryKind.fact, "User is often active around Springfield Road", emptyList(), said.copy(type = com.ganguydhrubo.aira.core.learn.memory.MemoryContext.INFERRED, quote = "Summarise a few things yourself and write them to memory")).getOrThrow()
        val vm = vm()
        assertEquals("Aira's conclusion on Oct 23, at your request: “Summarise a few things yourself and write them to memory”", vm.ui.value.rows.first { it.content == "User is often active around Springfield Road" }.source)
        // The switch is off by default, and stays saved once turned on
        assertFalse(vm.ui.value.switches.inferMemories)
        vm.setSwitches { it.copy(inferMemories = true) }
        runCurrent()
        assertTrue(MemorySettings(settingsFile).switches.value.inferMemories)
    }

    @Test fun memoriesListAllKindsWithKind() = runTest {
        val vm = vm()
        assertEquals(
            setOf("User lives in Springfield", "User wants no coriander in takeout", "User drinks coffee without sugar"),
            vm.ui.value.rows.map { it.content }.toSet(),
        )
        assertEquals(MemoryKind.fact, vm.ui.value.rows.first { it.content == "User lives in Springfield" }.kind)
        assertEquals("Written by you", vm.ui.value.rows.first { it.content == "User lives in Springfield" }.source)
        assertEquals("You said on Oct 23: “From now on never put coriander in my takeout”", vm.ui.value.rows.first { it.kind == MemoryKind.preference }.source)
    }

    @Test fun pendingCollectsProceduresAndCounts() = runTest {
        val vm = vm()
        vm.select(Segment.Pending); runCurrent()
        assertEquals(listOf("Compare prices before ordering takeout"), vm.ui.value.pending.map { it.content })
        assertEquals(1, vm.ui.value.pendingCount)
        assertEquals(3, vm.ui.value.rows.size)
        vm.approve(vm.ui.value.pending.single().id); runCurrent()
        assertTrue(vm.ui.value.pending.isEmpty())
        assertEquals(0, vm.ui.value.pendingCount)
        assertTrue("Compare prices before ordering takeout" in vm.ui.value.rows.map { it.content })
    }

    @Test fun searchUsesIndex() = runTest {
        val vm = vm()
        vm.search("coffee"); runCurrent()
        assertEquals(listOf("User drinks coffee without sugar"), vm.ui.value.rows.map { it.content })
        vm.search(""); runCurrent()
        // An empty query sorts by update time, newest first
        assertEquals(3, vm.ui.value.rows.size)
    }

    @Test fun editPersists() = runTest {
        val vm = vm()
        val id = vm.ui.value.rows.first { it.kind == MemoryKind.fact }.id
        vm.edit(id, "User lives in Springfield Heights", listOf("home", "address")); runCurrent()
        val row = vm.ui.value.rows.first { it.id == id }
        assertEquals("User lives in Springfield Heights", row.content)
        assertEquals(listOf("home", "address"), row.keywords)
        assertEquals("User lives in Springfield", row.replaces)
        vm.setPinned(id, true); runCurrent()
        assertTrue(vm.ui.value.rows.first { it.id == id }.pinned)
        vm.delete(id); runCurrent()
        assertTrue(vm.ui.value.rows.none { it.id == id })
    }

    @Test fun manualAddSensitiveShowsMessage() = runTest {
        val vm = vm()
        vm.add(MemoryKind.fact, "My payment password is 123456", emptyList()); runCurrent()
        assertEquals("I don’t remember this kind of information", vm.ui.value.message)
        assertEquals(3, vm.ui.value.rows.size)
        vm.dismissMessage()
        vm.add(MemoryKind.fact, "User's mother is called Mum", emptyList()); runCurrent()
        assertEquals(4, vm.ui.value.rows.size)
        assertEquals("Written by you", vm.ui.value.rows.first { it.content == "User's mother is called Mum" }.source)
    }

    @Test fun clearAllNeedsTwoConfirms() = runTest {
        val vm = vm()
        vm.requestClear(); runCurrent()
        assertEquals(1, vm.ui.value.clearStage)
        vm.confirmClear(); runCurrent()
        assertEquals(2, vm.ui.value.clearStage)
        assertEquals(0, wiped)
        vm.confirmClear(); runCurrent()
        assertEquals(1, wiped)
        assertEquals(0, vm.ui.value.clearStage)
        vm.requestClear(); vm.cancelClear(); runCurrent()
        assertEquals(1, wiped)
    }

    @Test fun brokenNoticeShown() = runTest {
        val vm = vm()
        broken.value = "memory.bin.broken-20261023120000"; runCurrent()
        assertEquals("memory.bin.broken-20261023120000", vm.ui.value.brokenNotice)
    }

    @Test fun switchesPersist() = runTest {
        val vm = vm()
        assertTrue(vm.ui.value.switches.useMemory && vm.ui.value.switches.autoRemember)
        assertTrue(vm.ui.value.switches.learnSkills)
        vm.setSwitches { it.copy(autoRemember = false, learnSkills = false) }; runCurrent()
        assertFalse(vm.ui.value.switches.autoRemember)
        val reread = MemorySettings(settingsFile).switches.value
        assertFalse(reread.autoRemember); assertFalse(reread.learnSkills); assertTrue(reread.useMemory)
    }

    private fun skillMd(name: String, body: String) = "---\nname: $name\ndisplay: Meeting notes tidy-up\ndescription: Turn meeting records into decisions and to-dos\n---\n$body"
    private fun fullMd(name: String, steps: String) = skillMd(name, "## Entry\nOpen a meeting record\n## Steps\n$steps\n## Common mistakes\nMissing a decision\n## Done when (proof)\nThe notes contain decisions and to-dos\n## When to stop and hand over\nWhen a login is needed")

    private fun TestScope.skillsVm(skills: com.ganguydhrubo.aira.task.MapSkills, builtin: Set<String> = emptySet()): MemoryViewModel =
        MemoryViewModel(store, MemorySettings(File(tmp.newFolder(), "s.json")), skills, backgroundScope, builtinSkillNames = builtin)
            .also { it.select(Segment.Skills); runCurrent() }

    @Test fun approveWithEdit() = runTest {
        val skills = com.ganguydhrubo.aira.task.MapSkills()
        skills.putPending("d1", com.ganguydhrubo.aira.core.learn.skills.PersonalSkill("meeting-notes", skillMd("meeting-notes", "## Steps\n1. Tap search"), com.ganguydhrubo.aira.core.learn.skills.SkillStatus.pending, "r1", null, 0, emptyList()))
        val vm = skillsVm(skills)
        assertEquals(listOf("d1"), vm.ui.value.skills.drafts.map { it.id })
        // The edited full text goes through the same validation: missing sections, sensitive information, and mentioning a tool that does not exist are all rejected
        vm.approveSkill("d1", skillMd("meeting-notes", "## Steps\n1. Tap the search box")); runCurrent()
        assertTrue(vm.ui.value.message!!.contains("five sections"))
        vm.dismissMessage()
        vm.approveSkill("d1", fullMd("meeting-notes", "The payment password is 123456")); runCurrent()
        assertEquals("I don’t remember this kind of information", vm.ui.value.message)
        vm.dismissMessage()
        vm.approveSkill("d1", fullMd("meeting-notes", "Open it with `missing_tool`")); runCurrent()
        assertEquals("It mentions tools Aira doesn’t have", vm.ui.value.message)
        assertEquals(1, vm.ui.value.skills.drafts.size)
        vm.approveSkill("d1", fullMd("renamed", "1. Use `phone_tap` to tap the search box")); runCurrent()
        assertTrue(vm.ui.value.skills.drafts.isEmpty())
        val got = skills.get("meeting-notes")!!
        assertTrue(got.markdown.contains("Use `phone_tap` to tap the search box"))
        assertTrue(got.markdown.startsWith("---\nname: meeting-notes\n"))
        assertEquals(listOf("meeting-notes"), vm.ui.value.skills.installed.map { it.name })
    }

    @Test fun updateDraftShowsChangedLines() = runTest {
        val old = com.ganguydhrubo.aira.core.learn.skills.PersonalSkill("meeting-notes", skillMd("meeting-notes", "## Steps\n1. Tap search\n2. Tidy up the to-dos"), com.ganguydhrubo.aira.core.learn.skills.SkillStatus.active, "r0", null, 0, emptyList())
        val skills = com.ganguydhrubo.aira.task.MapSkills(old)
        skills.putPending("d2", old.copy(markdown = skillMd("meeting-notes", "## Steps\n1. Tap search\n2. Add the owner"), replacesDraftOf = "meeting-notes"))
        val vm = skillsVm(skills)
        assertEquals(listOf("+ 2. Add the owner", "- 2. Tidy up the to-dos"), vm.ui.value.skills.drafts.single().changedLines)
    }

    @Test fun restoreSuspended() = runTest {
        val s = com.ganguydhrubo.aira.core.learn.skills.PersonalSkill("meeting-notes", skillMd("meeting-notes", "## Steps\n1. Tap search"), com.ganguydhrubo.aira.core.learn.skills.SkillStatus.suspended, "r0", null, 0, listOf("failed", "verified", "unverified"))
        val skills = com.ganguydhrubo.aira.task.MapSkills(s)
        val vm = skillsVm(skills)
        val row = vm.ui.value.skills.installed.single()
        assertTrue(row.suspended)
        assertEquals(listOf("Didn’t work out", "Check passed", "Couldn’t verify"), row.recent)
        vm.restoreSkill("meeting-notes"); runCurrent()
        assertEquals(com.ganguydhrubo.aira.core.learn.skills.SkillStatus.active, skills.get("meeting-notes")!!.status)
        assertTrue(skills.get("meeting-notes")!!.outcomes.isEmpty())
        assertTrue(!vm.ui.value.skills.installed.single().suspended)
        vm.suspendSkill("meeting-notes"); runCurrent()
        assertTrue(vm.ui.value.skills.installed.single().suspended)
        vm.deleteSkill("meeting-notes"); runCurrent()
        assertTrue(vm.ui.value.skills.installed.isEmpty())
    }

    // ---- Importing a skill shared by someone else (#165) ----

    @Test fun importedSkillWaitsInPendingThenTrial() = runTest {
        val skills = com.ganguydhrubo.aira.task.MapSkills()
        val vm = skillsVm(skills)
        assertEquals(null, vm.importSkill(fullMd("meeting-notes", "1. Use `phone_tap` to tap the search box"))); runCurrent()
        assertEquals(Segment.Pending, vm.ui.value.segment)
        assertEquals("Imported. Review it under “To review”.", vm.ui.value.message)
        val draft = vm.ui.value.skills.drafts.single()
        assertTrue(draft.imported)
        assertTrue(skills.get("meeting-notes") == null)
        vm.approveSkill(draft.id); runCurrent()
        val got = skills.get("meeting-notes")!!
        assertTrue(got.imported)
        assertTrue(vm.ui.value.skills.installed.single().imported)
    }

    @Test fun importRefusesBadOrClashingSkills() = runTest {
        val vm = skillsVm(com.ganguydhrubo.aira.task.MapSkills(), builtin = setOf("meeting-notes"))
        assertEquals("A built-in skill already has this name. Rename it and try again.", vm.importSkill(fullMd("meeting-notes", "1. Tap the search box")))
        assertTrue(vm.importSkill(skillMd("other", "## Steps\n1. Tap the search box"))!!.contains("five sections"))
        // The reason is shown by the import box itself, and the page does not pop up another hint
        assertEquals(null, vm.ui.value.message)
        assertTrue(vm.ui.value.skills.drafts.isEmpty())
    }

    @Test fun importedDraftIsCheckedEvenWhenNotEdited() = runTest {
        val skills = com.ganguydhrubo.aira.task.MapSkills()
        val imported = com.ganguydhrubo.aira.core.learn.skills.PersonalSkill("meeting-notes", fullMd("meeting-notes", "Open it with `missing_tool`"),
            com.ganguydhrubo.aira.core.learn.skills.SkillStatus.pending, null, null, 0, emptyList(), source = com.ganguydhrubo.aira.core.learn.skills.PersonalSkill.SOURCE_IMPORTED)
        skills.putPending("d1", imported)
        skills.putPending("d2", imported.copy(name = "learned", markdown = fullMd("learned", "Open it with `missing_tool`"), learnedFrom = "r1", source = null))
        val vm = skillsVm(skills)
        vm.approveSkill("d1"); runCurrent()
        assertEquals("It mentions tools Aira doesn’t have", vm.ui.value.message)
        assertTrue(skills.get("meeting-notes") == null)
        // A self-learned draft was already checked against that run's tools when drafted, so if unedited it is accepted as before
        vm.approveSkill("d2"); runCurrent()
        assertTrue(skills.get("learned") != null)
    }
}
