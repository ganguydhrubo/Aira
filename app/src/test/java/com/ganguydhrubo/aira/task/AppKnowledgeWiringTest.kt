package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.RunOutcome
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.assembly.knownTools
import com.ganguydhrubo.aira.core.learn.knowledge.AppKnowledgeDraft
import com.ganguydhrubo.aira.core.learn.knowledge.AppKnowledgeDrafter
import com.ganguydhrubo.aira.core.learn.knowledge.AppKnowledgeStage
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.knowledge.AppKnowledgeFiles
import com.ganguydhrubo.aira.settings.MemorySwitches
import com.ganguydhrubo.aira.memory.ui.SkillsUi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppKnowledgeWiringTest {
    @get:Rule val texts = PlainTexts()

    @get:Rule val tmp = TemporaryFolder()
    private val knowledge = KnowledgeStore(KnowledgeStore.loadBundled())
    private val facts = "- The search box at the top of the home page opens the search page; results are split into Products and Users tabs."
    private val more = "$facts\n- The \"My\" page has \"My listings\", which lists the items the user has put up for sale."
    private val unreviewed = TaskState.Succeeded("Checked", verified = false, reviewed = false)

    private fun runEvents(trial: Boolean = false, steps: Int = 5): List<RunEvent> {
        val out = mutableListOf<RunEvent>(RunEvent.Observed(1, 1, "Reddit home", place = Place.app("com.reddit.frontpage")))
        listOf("phone_launch_app", "phone_tap", "phone_tap", "phone_scroll", "phone_tap").take(steps).forEachIndexed { i, name ->
            out += RunEvent.ModelReply((i + 2).toLong(), i + 1, "", name,
                if (i == 0) """{"package":"com.reddit.frontpage"}""" else """{"x":500,"y":500}""", null, null, null)
            out += RunEvent.ToolResult((i + 20).toLong(), i + 1, name, """{"ok":true}""", true, null)
        }
        if (trial) out += RunEvent.State(99, "knowledge_trial_used", "reddit")
        out += RunEvent.TaskEnded(100, "succeeded", "done")
        return out
    }

    private fun aftermath(events: List<RunEvent>, end: TaskState = unreviewed, outcome: RunOutcome = RunOutcome.Done, origin: RunOrigin = RunOrigin.Ui) =
        RunAftermath("c1", "r1", "Check Reddit", end, emptyList(), emptyList(), emptyList(), emptySet(), knownTools(), { events },
            origin = origin, knowledge = knowledge, outcome = outcome)

    private var seq = 0
    private fun learning(files: AppKnowledgeFiles, model: TextModel, learn: Boolean = true) = RunLearning(MemorySwitches(learnSkills = learn), null, MapSkills(),
        GuideCatalog.loadBundled(), null, null, { "d${++seq}" }, appDrafter = AppKnowledgeDrafter(model), appDrafts = files)

    @Test fun draftRequiresApprovalThenDoneTrialVerifies() = runBlocking {
        val files = AppKnowledgeFiles(tmp.root)
        val learning = learning(files, TextModel(facts))
        val notes = learning.learn(aftermath(runEvents()))
        assertEquals(AppKnowledgeStage.Draft, files.all().single().stage)
        assertEquals("Aira noted a few facts about Reddit for you to review", notes.skillNotes.single().text)
        assertTrue(files.notes().isEmpty())
        files.approve(files.all().single().id)
        assertTrue(files.notes().getValue("reddit").trial)
        // Judged as done, no verification run: trial becomes official
        learning.learn(aftermath(runEvents(trial = true, steps = 1)))
        assertEquals(AppKnowledgeStage.Verified, files.all().single().stage)
    }

    @Test fun failedRunLearnsALessonAndLaterRevisionReplaces() = runBlocking {
        val files = AppKnowledgeFiles(tmp.root)
        val gaveUp = TaskState.Failed("Could not find the \"My listings\" entry", FailKind.GaveUp)
        learning(files, TextModel(facts)).learn(aftermath(runEvents(steps = 3), gaveUp, RunOutcome.Unknown))
        val first = files.all().single()
        assertTrue(first.lesson)
        files.approve(first.id)
        // Once more: draft a revision of the one in use
        val notes = learning(files, TextModel(more)).learn(aftermath(runEvents()))
        assertEquals("Aira revised its notes on Reddit for you to review", notes.skillNotes.single().text)
        val ui = SkillsUi.of(MapSkills(), files).appKnowledge.single { it.stage == AppKnowledgeStage.Draft }
        assertTrue(ui.revision)
        assertEquals(listOf("+ - The \"My\" page has \"My listings\", which lists the items the user has put up for sale."), ui.changedLines)
        // One is already waiting for confirmation: do not ask the model again
        val idle = TextModel()
        learning(files, idle).learn(aftermath(runEvents()))
        assertTrue(idle.requests.isEmpty())
    }

    @Test fun versionShadowedByARevisionOnTrialIsShownAsReplaced() {
        val files = AppKnowledgeFiles(tmp.root)
        files.putPending(AppKnowledgeDraft("v1", "reddit", "p", facts, "r", AppKnowledgeStage.Draft, 1))
        files.approve("v1"); files.recordTrial("reddit", true)
        files.putPending(AppKnowledgeDraft("v2", "reddit", "p", more, "r", AppKnowledgeStage.Draft, 2, revises = "v1"))
        assertTrue(SkillsUi.of(MapSkills(), files).appKnowledge.none { it.replaced })
        files.approve("v2")
        val rows = SkillsUi.of(MapSkills(), files).appKnowledge.associateBy { it.id }
        assertTrue(rows.getValue("v1").replaced)
        assertFalse(rows.getValue("v2").replaced)
    }

    @Test fun notLearnedWhenOffCancelledOrNotFromChat() = runBlocking {
        for ((a, learn) in listOf(
            aftermath(runEvents()) to false,
            aftermath(runEvents(), TaskState.Cancelled, RunOutcome.Unknown) to true,
            aftermath(runEvents(), origin = RunOrigin.Trigger) to true,
        )) {
            val files = AppKnowledgeFiles(tmp.newFolder())
            val model = TextModel(facts)
            learning(files, model, learn).learn(a)
            assertTrue(files.all().isEmpty() && model.requests.isEmpty())
        }
    }
}
