package com.ganguydhrubo.aira.core.learn.teach

import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.knowledge.GuideView
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.learn.skills.InMemoryPersonalSkills
import com.ganguydhrubo.aira.core.learn.skills.PersonalSkill
import com.ganguydhrubo.aira.core.learn.skills.SkillDrafter
import com.ganguydhrubo.aira.core.learn.skills.SkillStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TeachTraceTest {
    private val own = "com.ganguydhrubo.aira"
    private val id = "a".repeat(32)
    private val secret = "verification code is 123456"
    private val card = "4242424242424242"

    private fun session(phase: TeachPhase = TeachPhase.Recording) =
        TeachSession(id, "Find the filter entrance", phase)

    private fun obs(
        kind: TeachEventKind,
        pkg: String = "com.example.app",
        at: Long = 1_000,
        text: String? = null,
        description: String? = null,
        viewId: String? = null,
        title: String? = null,
        className: String? = null,
        password: Boolean = false,
        displayId: Int = TEACH_MAIN_DISPLAY,
    ) = TeachObservation(at, kind, pkg, className, title, text, description, viewId, password, displayId)

    @Test fun doesNotCollectBeforeStartOrWhilePaused() {
        listOf(TeachPhase.Idle, TeachPhase.Ready, TeachPhase.Paused, TeachPhase.Interrupted, TeachPhase.Reviewing).forEach { phase ->
            val s = session(phase)
            assertSame(s, TeachTrace.reduce(s, obs(TeachEventKind.Click, description = "Filter"), own))
        }
        assertFalse(TeachPhase.Ready.collects())
        assertFalse(TeachPhase.Paused.collects())
        assertTrue(TeachPhase.Recording.blocksTasks())
        assertTrue(TeachPhase.Paused.blocksTasks())
        assertFalse(TeachPhase.Interrupted.blocksTasks())
        assertFalse(TeachPhase.Reviewing.blocksTasks())
    }

    @Test fun ignoresOwnUiAndOtherDisplays() {
        val s = session()
        assertSame(s, TeachTrace.reduce(s, obs(TeachEventKind.Click, pkg = own, description = "Learning"), own))
        assertSame(s, TeachTrace.reduce(s, obs(TeachEventKind.Click, pkg = own, description = "Pause"), own))
        assertSame(s, TeachTrace.reduce(s, obs(TeachEventKind.Click, description = "Filter", displayId = 5), own))
        assertSame(s, TeachTrace.reduce(s, obs(TeachEventKind.Click, pkg = "  "), own))
    }

    @Test fun recordingRequiresAVisibleStopControl() {
        assertFalse(TeachWatch.allowsCollecting(false))
        assertTrue(TeachWatch.allowsCollecting(true))
        val recording = session(TeachPhase.Recording)
        val stopped = recording.copy(phase = TeachWatch.afterControlLost(recording.phase))
        assertEquals(TeachPhase.Interrupted, stopped.phase)
        assertFalse(stopped.phase.collects())
        assertSame(stopped, TeachTrace.reduce(stopped, obs(TeachEventKind.Click, description = "Filter"), own))
        assertEquals(TeachPhase.Interrupted, TeachWatch.afterControlLost(TeachPhase.Paused))
        assertEquals(TeachPhase.Reviewing, TeachWatch.afterControlLost(TeachPhase.Reviewing))
    }

    @Test fun onlyDemonstratedSkillsRetireTheirTrace() {
        val demo = com.ganguydhrubo.aira.core.learn.skills.PersonalSkill(
            "demo-aaaaaaaa", "---\nsource: demonstrated\n---\nbody", com.ganguydhrubo.aira.core.learn.skills.SkillStatus.pending,
            "teach:$id", null, 0L, emptyList(), source = TeachSkill.SOURCE,
        )
        val learned = demo.copy(source = null, learnedFrom = "run-1", markdown = "---\nsource: learned\n---\nbody")
        assertTrue(TeachSkill.retiresTrace(demo, id))
        assertFalse(TeachSkill.retiresTrace(learned, id))
        assertFalse(TeachSkill.retiresTrace(demo.copy(learnedFrom = "teach:short"), id))
        assertFalse(TeachSkill.retiresTrace(demo.copy(source = "user", markdown = "---\nsource: user\n---\nbody"), id))
    }

    @Test fun mergesRedundantEventsAndKeepsWindowPackage() {
        var s = session()
        repeat(5) { i ->
            s = TeachTrace.reduce(s, obs(TeachEventKind.Scroll, at = 1_000L + i * 100, title = "List"), own)
        }
        s = TeachTrace.reduce(s, obs(TeachEventKind.Click, at = 3_000, description = "Filter", pkg = "com.example.app"), own)
        s = TeachTrace.reduce(s, obs(TeachEventKind.Click, at = 3_100, description = "Filter"), own)
        s = TeachTrace.reduce(s, obs(TeachEventKind.Text, at = 4_000, description = "Keyword", text = "Boston"), own)
        s = TeachTrace.reduce(s, obs(TeachEventKind.Text, at = 4_400, description = "Keyword", text = "Boston South"), own)
        s = TeachTrace.reduce(s, obs(TeachEventKind.Window, at = 6_000, pkg = "com.other.app", title = "Results", className = "com.other.app.ResultActivity"), own)
        assertEquals(listOf(TeachKind.Scroll, TeachKind.Click, TeachKind.Type, TeachKind.Window), s.steps.map { it.kind })
        assertEquals("com.example.app", s.steps[1].packageName)
        assertEquals("com.other.app", s.steps[3].packageName)
        assertEquals("Results", s.steps[3].window)
        assertFalse(TeachCodec.encode(s).contains("Boston"))
    }

    @Test fun omitsSecretsAndDoesNotInventCoordinates() {
        var s = session()
        s = TeachTrace.reduce(s, obs(TeachEventKind.Text, description = "Verification code", text = secret, password = true, viewId = "com.example.app:id/otp"), own)
        s = TeachTrace.reduce(s, obs(TeachEventKind.Click, at = 5_000, text = card), own)
        s = TeachTrace.reduce(s, obs(TeachEventKind.Click, at = 9_000), own)
        val encoded = TeachCodec.encode(s)
        assertFalse(encoded.contains("123456"))
        assertFalse(encoded.contains(card))
        assertTrue(s.steps[0].sensitiveOmitted)
        assertTrue(s.steps[1].sensitiveOmitted)
        assertTrue(s.steps[2].insufficient)
        assertTrue(s.steps[2].needsClarification)
        assertFalse(s.steps[0].needsClarification && s.steps[0].nodeName == null && s.steps[0].viewId != null)
        val line = teachLine(s.steps[2])
        assertTrue(line.contains("no reliable"))
        assertFalse(Regex("\\d+\\s*,\\s*\\d+").containsMatchIn(line))
        assertFalse(teachGoalAccepted("password is 123456"))
        val edited = TeachTrace.annotate(s, s.steps[0].id, secret, null)
        assertTrue(edited is TeachEdit.Secret)
        assertFalse(TeachCodec.encode(s).contains("123456"))
    }

    @Test fun namedClickNeedsNoClarificationAndRemovalDropsTheStep() {
        var s = TeachTrace.reduce(session(), obs(TeachEventKind.Click, description = "Filter"), own)
        assertFalse(s.steps.single().needsClarification)
        assertFalse(s.steps.single().insufficient)
        val note = TeachTrace.annotate(s, s.steps.single().id, null, "The filter is at the top right, not the bottom tab")
        s = (note as TeachEdit.Ok).session
        assertTrue(teachLine(s.steps.single()).contains("[You explained]"))
        s = TeachTrace.remove(s, s.steps.single().id)
        assertTrue(s.steps.isEmpty())
    }

    @Test fun allPasswordEventsOmitUnmaskedContent() {
        val raw = "FakePasswordValue79"
        for (kind in TeachEventKind.entries) {
            val captured = TeachTrace.reduce(session(), obs(kind, text = raw,
                description = raw, title = raw, viewId = "app:id/$raw", password = true), own)
            assertTrue(kind.name, captured.steps.single().sensitiveOmitted)
            assertFalse(kind.name, TeachCodec.encode(captured).contains(raw))
            assertFalse(kind.name, teachLine(captured.steps.single()).contains(raw))
        }
    }

    @Test fun legacySensitiveStepsLoseStoredLabelsWithoutChangingOtherSteps() {
        val session = TeachTrace.reduce(session(), obs(TeachEventKind.Click, text = "ordinary label"), own)
        val ordinary = session.steps.single()
        val legacy = ordinary.copy(id = 2, nodeName = "legacy secret", sensitiveOmitted = true)
        val redacted = TeachTrace.redactStored(session.copy(steps = listOf(ordinary, legacy)))
        assertEquals(ordinary, redacted.steps.first())
        assertFalse(TeachCodec.encode(redacted).contains("legacy secret"))
        assertTrue(redacted.steps.last().needsClarification)
    }

    @Test fun draftStaysPendingAndUnverifiedUntilAccepted() = runBlocking {
        val s = TeachTrace.reduce(session(), obs(TeachEventKind.Click, description = "Filter", title = "List"), own)
        val model = FakeModel(ModelReply(listOf(Part.Text("The trial run succeeded; the entrance does not exist.")), StopReason.EndTurn, null))
        val drafted = TeachDraft.draft(s, TeachRoute.fold(s.steps, emptySet(), emptySet()) { it }, model, emptySet(), null, emptySet(), { false }, 10L)
        assertTrue(drafted != null)
        val skill = drafted!!.skill
        assertEquals(SkillStatus.pending, skill.status)
        assertEquals(TeachSkill.SOURCE, skill.source)
        assertTrue(skill.markdown.contains(TeachSkill.NOT_TRIAL_RUN))
        assertTrue(skill.markdown.contains(TeachSkill.NOT_ABSENT))
        assertTrue(skill.markdown.contains(TeachSkill.STOP_IF_UNMATCHED))
        assertTrue(skill.markdown.contains("[Observed]"))
        assertFalse(skill.markdown.contains("The trial run succeeded"))
        assertNull(SkillDrafter.validate(skill.markdown, emptySet(), null))
        val request = model.requests.single().joinToString { it.parts.filterIsInstance<Part.Text>().joinToString { p -> p.text } }
        assertTrue(request.contains("Filter"))
        assertFalse(request.contains(secret))

        val store = InMemoryPersonalSkills()
        TeachPublish.toPending(store, "draft1", skill)
        val pendingCatalog = GuideCatalog.withPersonal(GuideCatalog.loadBundled(), store)
        assertTrue(pendingCatalog.items.none { it.name == skill.name })
        val read = pendingCatalog.view(skill.name)
        assertTrue(read is GuideView.Failed)

        val trial = skill.copy(status = SkillStatus.trial)
        val live = GuideCatalog.withPersonal(GuideCatalog.loadBundled(), InMemoryPersonalSkills(trial))
        val found = live.view(skill.name) as GuideView.Found
        assertTrue(found.content.contains("not trial-run"))
        assertTrue(found.content.contains("stop using this skill"))
        assertTrue(found.info.description.contains("not trial-run"))
        assertFalse(found.content.contains("trial-run succeeded"))
    }

    @Test fun directEnableIsRejected() {
        val skill = PersonalSkill("demo-aaaaaaaa", "x", SkillStatus.active, "teach:$id", null, 0L, emptyList(), source = TeachSkill.SOURCE)
        val failed = runCatching { TeachPublish.toPending(InMemoryPersonalSkills(), "d", skill) }
        assertTrue(failed.isFailure)
    }
}
