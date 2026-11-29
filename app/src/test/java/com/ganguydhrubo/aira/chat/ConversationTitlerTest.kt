package com.ganguydhrubo.aira.chat

import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversationTitlerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A model that replies with fixed text; throws when [fail] is set, and never replies when [hang] is set. */
    private class Titler(private val reply: String = "", private val fail: Boolean = false, private val hang: Boolean = false) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 8_000, reasoning = false)
        val requests = mutableListOf<List<Message>>()
        var system: String? = null
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            this.system = system
            requests += messages
            if (fail) error("offline")
            if (hang) delay(60_000)
            return ModelReply(listOf(Part.Text(reply)), StopReason.EndTurn, null)
        }
    }

    private fun store() = ConversationStore(tmp.newFolder("c"))
    private fun text(m: Titler) = m.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("") { it.text }

    @Test fun titlesTheFirstMessageOnce() = runBlocking {
        val s = store()
        val id = s.newConversation()
        val m = Titler("Sichuan food nearby")
        ConversationTitler.ensure(s, id, "Show me the highest-rated Sichuan restaurants nearby", models = { listOf(m) })
        assertEquals("Sichuan food nearby", s.title(id))
        // Asking again (the model words it differently) neither changes it nor makes another request
        val again = Titler("Another name")
        ConversationTitler.ensure(s, id, "Second sentence", models = { listOf(again) })
        assertEquals("Sichuan food nearby", s.title(id))
        assertTrue(again.requests.isEmpty())
    }

    @Test fun promptCarriesOnlyTheFirstMessage() = runBlocking {
        val m = Titler("Book train tickets")
        ConversationTitler.generate(listOf(m), "Book train tickets for tomorrow")
        assertEquals("<message>\nBook train tickets for tomorrow\n</message>", text(m))
    }

    /** The first sentence asked on a browser page: the page description is not handed to the title model, only what the user said. */
    @Test fun pageContextIsNotPartOfTheTitleInput() = runBlocking {
        val m = Titler("Pick headphones")
        val first = com.ganguydhrubo.aira.core.agent.AttachedPage.compose(
            com.ganguydhrubo.aira.core.agent.AttachedPage.Page("https://shop.example.com/s", "Search results"), "Pick the best reviewed one")
        assertEquals("Pick headphones", ConversationTitler.generate(listOf(m), first))
        assertTrue(text(m).contains("Pick the best reviewed one"))
        assertFalse(text(m).contains("shop.example.com"))
    }

    @Test fun notRegeneratedOnceTheConversationHasTurns() = runBlocking {
        val s = store()
        val id = s.newConversation()
        s.append(id, Turn("Check the weather", "Sunny", "succeeded"))
        val m = Titler("Weather")
        ConversationTitler.ensure(s, id, "Check the weather", models = { listOf(m) })
        assertNull(s.title(id))
        assertTrue(m.requests.isEmpty())
        // An old conversation has no title, and the list still shows the first sentence
        assertEquals("Check the weather", s.list().single().title)
    }

    @Test fun failureLeavesNoTitle() = runBlocking {
        val s = store()
        val id = s.newConversation()
        ConversationTitler.ensure(s, id, "Check the weather", models = { listOf(Titler(fail = true)) })
        assertNull(s.title(id))
        s.append(id, Turn("Check the weather", "Sunny", "succeeded"))
        assertEquals("Check the weather", s.list().single().title)
    }

    @Test fun fallsBackToTheNextModelAndTimesOut() = runBlocking {
        assertEquals("Weather", ConversationTitler.generate(listOf(Titler(fail = true), Titler("Weather")), "Check the weather"))
        assertNull(ConversationTitler.generate(listOf(Titler(hang = true)), "Check the weather", timeoutMs = 50))
        assertNull(ConversationTitler.generate(emptyList(), "Check the weather"))
    }

    @Test fun screenOnlyMessageIsNotTitled() = runBlocking {
        val m = Titler("Screen")
        val line = com.ganguydhrubo.aira.core.screen.user.UserScreenMessage.line("abc")
        assertNull(ConversationTitler.generate(listOf(m), line))
        assertTrue(m.requests.isEmpty())
        // With an accompanying note, only the note is given to the model
        ConversationTitler.generate(listOf(m), line + "\nWhat is this")
        assertEquals("<message>\nWhat is this\n</message>", text(m))
    }

    @Test fun cleansTheReply() {
        assertEquals("Sichuan food nearby", ConversationTitler.clean("\u300CSichuan food nearby\u300D"))
        assertEquals("Sichuan food nearby", ConversationTitler.clean("Title: Sichuan food nearby."))
        assertEquals("Book train", ConversationTitler.clean("\"Book train\"\nExtra explanation"))
        assertEquals(16, ConversationTitler.clean("\u3042".repeat(40))!!.length)
        assertNull(ConversationTitler.clean("  \n "))
        assertNull(ConversationTitler.clean("\u300C\u300D"))
    }

    @Test fun titleCarriesLanguageDirective() = runBlocking {
        val s = store()
        val id = s.newConversation()
        val m = Titler("Open WhatsApp")
        ConversationTitler.ensure(s, id, "open whatsapp say hello to Ved", models = { listOf(m) }, language = "en")
        val capturedSystemPrompt = m.system!!
        assertTrue(capturedSystemPrompt.contains("Communication & Reasoning Language"))
        assertTrue(capturedSystemPrompt.contains("final replies in English"))
        assertEquals("Open WhatsApp", s.title(id))
    }

    @Test fun nullAndSystemMirrorUserPromptWithoutFabricatedTag() = runBlocking {
        for (language in listOf(null, "", "system")) {
            val m = Titler("Open WhatsApp")
            ConversationTitler.generate(listOf(m), "open whatsapp say hello to Ved", language = language)
            val capturedSystemPrompt = m.system!!
            assertTrue(capturedSystemPrompt.contains("Always mirror the language of the user's prompt"))
            assertFalse(capturedSystemPrompt.contains("final replies in English."))
            assertFalse(capturedSystemPrompt.contains("You must think, formulate all progress notes"))
        }
    }

    @Test fun cjkAndAlphabeticTitlesUseDifferentLimits() = runBlocking {
        val generatedCjkTitle = ConversationTitler.generate(listOf(Titler("\u3042".repeat(40))), "name this", language = "en")
        val generatedAlphabeticTitle = ConversationTitler.generate(listOf(Titler("a".repeat(60))), "name this", language = "en")
        assertEquals(16, generatedCjkTitle!!.length)
        assertEquals(40, generatedAlphabeticTitle!!.length)
    }

    @Test fun mixedScriptTitleUsesDeterministicLimit() = runBlocking {
        for (cjk in listOf("\u754C", "\uF900", "\uD840\uDC00")) {
            val reply = "a".repeat(20) + cjk + "b".repeat(30)
            val generatedTitle = ConversationTitler.generate(listOf(Titler(reply)), "name this", language = "en")
            assertEquals(cjk, 16, generatedTitle!!.length)
            assertEquals(cjk, "a".repeat(16), generatedTitle)
        }
    }

    @Test fun titleRoundTripsAndShowsInTheList() {
        val dir = tmp.newFolder("c")
        val a = ConversationStore(dir)
        val id = a.newConversation()
        assertFalse(a.setTitle(id, "  "))
        assertTrue(a.setTitle(id, "Sichuan food nearby"))
        assertFalse(a.setTitle(id, "Change it"))
        a.append(id, Turn("Show me the highest-rated Sichuan restaurants nearby", "OK", "succeeded"))
        val b = ConversationStore(dir)
        assertEquals("Sichuan food nearby", b.title(id))
        assertEquals("Sichuan food nearby", b.list().single().title)
        // The title does not go into the conversation file, and turns can still be read as before
        assertEquals(listOf("Show me the highest-rated Sichuan restaurants nearby"), b.turns(id).map { it.userText })
        assertNull(b.title("missing"))
    }
}
