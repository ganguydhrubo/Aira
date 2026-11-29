package com.ganguydhrubo.aira.core.learn.teach

import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeachDraftTest {
    private val id = "b".repeat(32)

    private class FixedModel(private val reply: String) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 8_000, reasoning = false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
            ModelReply(listOf(Part.Text(reply)), StopReason.EndTurn, null)
    }

    private suspend fun drafted(reply: String) = TeachDraft.draft(
        session(), route(), FixedModel(reply), emptySet(), null, emptySet(), { false }, 1_000L,
    )

    private fun session() = TeachSession(
        id = id,
        goal = "Search Example Feed for home renovation and save the first post",
        phase = TeachPhase.Reviewing,
        steps = listOf(
            TeachStep(
                id = 1, atMs = 1_000L, packageName = "com.example.feed", window = "Home",
                kind = TeachKind.Click, nodeName = "Search", viewId = null,
                insufficient = false, sensitiveOmitted = false, needsClarification = false,
            ),
        ),
    )

    private fun route() = TeachRoute(
        steps = listOf(
            RouteStep("com.example.feed", "Launch com.example.feed", null),
            RouteStep("com.example.feed", "[Observed] Clicked \"Search\" (com.example.feed · Home)", TeachKind.Click),
        ),
        apps = listOf(RouteApp("com.example.feed", "com.example.feed", false)),
        folded = listOf("Switched to \"Home screen\"", "Clicked \"Example Feed\""),
    )

    @Test fun requestTellsTheModelToUseDirectLaunchesAndLinks() {
        val req = TeachDraft.request(session(), route())
        assertTrue(req.contains("Launch com.example.feed"))
        assertTrue(req.contains("open <link> directly"))
        assertTrue(req.contains("do not write the home screen"))
    }

    @Test fun requestCarriesTheFoldedHumanSteps() {
        val req = TeachDraft.request(session(), route())
        assertTrue(req.contains("Already omitted because Aira can open things directly"))
        assertTrue(req.contains("Clicked \"Example Feed\""))
        assertTrue(req.contains("The typed text was not saved"))
    }

    @Test fun localAssemblyNeverMentionsTheDesktop() {
        val md = TeachDraft.assemble(session(), route(), "feed-search")
        assertFalse(md.contains("Home screen"))
        assertTrue(md.contains("Launch com.example.feed"))
    }

    @Test fun localAssemblyKeepsTheEvidenceCaveats() {
        val md = TeachDraft.assemble(session(), route(), "feed-search")
        assertTrue(md.contains(TeachSkill.NOT_ABSENT))
        assertTrue(md.contains(TeachSkill.NOT_TRIAL_RUN))
        assertTrue(md.contains(TeachSkill.STOP_IF_UNMATCHED))
    }

    /** The model writes in the language of the goal; a skill body without the local evidence labels must not cause the model draft to be dropped. */
    @Test fun modelDraftInTheGoalLanguageIsKeptWithoutEvidenceLabels() = runBlocking {
        val reply = """
            ---
            name: feed-search-save
            display: Search Example Feed and save the first note
            description: When the user wants to search Example Feed and save a note.
            apps: [com.example.feed]
            aliases: [save a example feed note]
            source: demonstrated
            ---
            ## Entry
            Open Example Feed directly. The search icon is at the top of the home feed.
            ## Steps
            1. Open Example Feed.
            2. Search for the requested keyword and open the first note.
            3. Tap the star at the bottom right to save it.
            ## Common mistakes
            The star is the third icon in the bottom bar, not the heart.
            ## Done when (proof)
            The star turns yellow and a "Saved" toast appears.
            ## When to stop and hand over
            Stop if a login wall appears.
        """.trimIndent()
        val skill = drafted(reply)
        assertNotNull(skill)
        assertTrue(skill!!.skill.markdown.contains("The star is the third icon in the bottom bar"))
        assertFalse(skill.skill.markdown.contains("assembled on this device from the demonstrated route"))
        assertTrue("a kept model draft must be marked as written by the model", skill.byModel)
    }

    /** When the model draft is malformed it still falls back to the local assembly, so the whole demonstration is not lost. */
    @Test fun brokenModelDraftFallsBackToLocalAssembly() = runBlocking {
        val skill = drafted("Just a sentence, no sections at all.")
        assertNotNull(skill)
        assertTrue(skill!!.skill.markdown.contains("assembled on this device from the demonstrated route"))
        assertFalse("a draft organised on this device must not be marked as written by the model", skill.byModel)
    }

    /** A model draft that says "trial run succeeded" is not accepted: the added source note must not whitewash that sentence. */
    @Test fun modelClaimingATrialRunFallsBackToTheLocalAssembly() = runBlocking {
        val reply = """
            ---
            name: feed-search-save
            display: Search Example Feed and save
            description: Use when asked to find renovation examples and save the first one
            apps: [com.example.feed]
            aliases: []
            source: demonstrated
            ---
            ## Entry
            Open Example Feed directly.
            ## Steps
            1. Tap search and type the keyword.
            ## Common mistakes
            Saving is at the bottom right, not the little heart.
            ## Done when (proof)
            The trial run succeeded, and the bottom shows it is saved.
            ## When to stop and hand over
            Stop at a login page.
        """.trimIndent()
        val skill = drafted(reply)
        assertNotNull(skill)
        assertFalse("a model draft claiming a successful trial run must not be accepted", skill!!.skill.markdown.contains("The trial run succeeded"))
        assertTrue(skill.skill.markdown.contains("assembled on this device from the demonstrated route"))
    }

    /** A route that has only "launch app" cannot be organised into a skill: a demonstration with no real operation must not become an empty shell. */
    @Test fun aRouteWithoutAnyRealActionProducesNoSkill() = runBlocking {
        val onlyLaunch = TeachRoute(
            steps = listOf(RouteStep("com.example.feed", "Launch com.example.feed", null)),
            apps = listOf(RouteApp("com.example.feed", "com.example.feed", false)),
            folded = emptyList(),
        )
        assertNull(TeachDraft.draft(session(), onlyLaunch, null, emptySet(), null, emptySet(), { false }, 1_000L))
    }
}
