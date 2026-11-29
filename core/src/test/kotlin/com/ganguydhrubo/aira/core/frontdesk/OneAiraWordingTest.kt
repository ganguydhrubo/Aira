package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.Conversation
import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.model.Part
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * To the user there is only Aira: the text the model can read (reply, call and phone prompts, the background markers of each turn, tool descriptions, previous turns given to the task)
 * must not carry the internal layering wording, otherwise the model will say "handed to the back office". The only exception is the one rule in the prompt that says "do not say this".
 */
class OneAiraWordingTest {
    private val inside = listOf("front desk", "frontdesk", "backend", "back end", "background task")

    private fun assertNoInsideWords(where: String, text: String) {
        val lower = text.lowercase()
        for (word in inside) assertFalse("$where contains \"$word\"", word in lower)
    }

    /** Remove the "do not mention how it works inside" rule (it has to name these words), and check the rest as usual. */
    private fun withoutTheDontSayRule(prompt: String): String {
        val start = prompt.indexOf("- Never mention how it works inside")
        assertTrue("the prompt lacks the \"do not mention how it works inside\" rule", start >= 0)
        val end = prompt.indexOf("\n- ", start + 1).takeIf { it > 0 } ?: prompt.length
        return prompt.removeRange(start, end)
    }

    @Test fun replyPromptsSpeakAsOneAira() {
        for (spoken in listOf(false, true)) {
            val prompt = DeskPrompt.user(spoken)
            assertTrue(prompt.startsWith(if (spoken) LlmBrain.SPOKEN_STYLE else "You are Aira"))
            assertNoInsideWords("reply prompt (spoken=$spoken)", withoutTheDontSayRule(prompt))
        }
    }

    @Test fun phonePromptSpeaksAsAira() {
        assertNoInsideWords("phone prompt", DeskPrompt.phone("goal: x", "policy"))
    }

    @Test fun markersAndToolDescriptionsCarryNoInsideWords() {
        assertNoInsideWords("background marker", LlmBrain.BACKGROUND_PREFIX)
        for (set in DeskToolSet.entries) assertNoInsideWords("tool description $set", DeskTools.specs(set).joinToString("\n"))
    }

    @Test fun earlierTurnsShowOnlyAira() {
        val turns = listOf(
            Turn("Book Japanese food for tomorrow", "OK, I will book it.", DeskTurn.STATUS, deskTasks = listOf("c1")),
            Turn("Also check the exchange rate", "", DeskTurn.STATUS, deskTasks = listOf("c2")),
            Turn("", "The Japanese food is booked", DeskTurn.REPORT_STATUS, deskTasks = listOf("c1")),
        )
        val text = (Conversation.context(turns)!!.parts.single() as Part.Text).text
        assertNoInsideWords("previous turns", text)
    }
}
