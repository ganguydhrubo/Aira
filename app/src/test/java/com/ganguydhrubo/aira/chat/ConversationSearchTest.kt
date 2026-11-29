package com.ganguydhrubo.aira.chat

import com.ganguydhrubo.aira.core.agent.AttachmentLines
import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.core.screen.user.UserScreenMessage
import com.ganguydhrubo.aira.chat.ui.ChatCopy
import com.ganguydhrubo.aira.chat.ui.ChatTarget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ConversationSearchTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun summary(id: String, title: String, updatedAt: Long = 0L, pinnedAt: Long? = null) =
        ConversationSummary(id, title, updatedAt, pinnedAt)

    private fun hits(store: ConversationStore, query: String, candidates: List<ConversationSummary> = store.list()) =
        runBlocking { store.search.search(query, candidates) }

    private fun ids(store: ConversationStore, query: String) =
        hits(store, query).hits.map { it.id }

    @Test fun titleMatchesNeedsEveryTermInTitle() {
        val store = ConversationStore(tmp.newFolder())
        val all = listOf(summary("a", "Hangzhou trip plan"), summary("b", "Hangzhou"), summary("c", "trip"))
        assertEquals(listOf("a"), store.search.titleMatches("Hangzhou plan", all).map { it.id })
        assertEquals(emptyList<String>(), store.search.titleMatches("Hangzhou meeting", all).map { it.id })
    }

    @Test fun termsOfSplitsOnWhitespaceAndDropsBlanks() {
        assertEquals(listOf("Hangzhou", "Lake"), ConversationSearch.termsOf("  Hangzhou\t Lake  "))
        assertEquals(emptyList<String>(), ConversationSearch.termsOf("   "))
        assertEquals(8, ConversationSearch.termsOf((1..12).joinToString(" ")).size)
        // full-width space and NBSP also count as separators; a repeated term is kept once
        assertEquals(listOf("Hangzhou", "Lake"), ConversationSearch.termsOf("Hangzhou\u3000Lake"))
        assertEquals(listOf("a", "b"), ConversationSearch.termsOf("a\u00A0b"))
        assertEquals(listOf("foo", "bar"), ConversationSearch.termsOf("foo foo bar"))
    }

    @Test fun fullWidthSpaceAndNbspSeparateTerms() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Hangzhou Lake", "Very nice", "succeeded"))
        assertEquals(listOf("a"), ids(store, "Hangzhou\u3000Lake"))
        assertEquals(listOf("a"), ids(store, "Hangzhou\u00A0Lake"))
    }

    /** The user text is searched only where the bubble shows it, like the sidebar title: attachment lines, page notes, quote headers and the screen line are hidden; the outcome code is not searched either. */
    @Test fun searchesOnlyWhatTheChatPageShows() {
        val store = ConversationStore(tmp.newFolder())
        val withFile = AttachmentLines.compose("Check this contract", listOf("/workspace/inbox/contract.pdf" to "2 KB"))
        val onPage = AttachedPage.compose(AttachedPage.Page("https://example.com/a", "Some page", "selected passage"), "What does this page say")
        val quoting = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, "Rain tomorrow afternoon"), "And the day after")
        store.append("a", Turn(withFile, "OK", "succeeded", result = "done"))
        store.append("b", Turn(onPage, "It is about the weather", "succeeded"))
        store.append("c", Turn("Check weather", "Sunny", "succeeded", steers = listOf(quoting)))
        store.append("d", Turn(UserScreenMessage.compose("s1", "What does this button do"), "It is settings", "succeeded"))
        store.append("e", Turn(AttachmentLines.compose("", listOf("/workspace/inbox/IMG_0001.jpg" to "2 MB")), "Received", "succeeded"))
        store.setTitle("e", "photo")
        // candidate titles first drop attachment lines and page notes, like the sidebar (ChatDrawer)
        val shown = store.list().map { it.copy(title = ChatCopy.plainTitle(it.title)) }
        fun found(q: String) = hits(store, q, shown).hits.map { it.id }
        for (q in listOf("workspace", "inbox", "KB", "Attachment", "done", "browser", "Title", "End of page", "Quoting", "https", "screen", "IMG", "jpg")) {
            assertEquals(q, emptyList<String>(), found(q))
        }
        // what is shown can still be found: text, file name, site, selected text, quoted passage
        assertEquals(listOf("a"), found("contract.pdf"))
        assertEquals(listOf("b"), found("example.com"))
        assertEquals(listOf("b"), found("selected passage"))
        assertEquals(listOf("c"), found("Rain tomorrow afternoon"))
        assertEquals(listOf("c"), found("day after"))
    }

    /** When the first message was only attachments, the title is generated or the attachment name, and a later turn that matches still gets a snippet. */
    @Test fun aFirstMessageWithoutWordsDoesNotHideLaterSnippets() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn(AttachmentLines.compose("", listOf("/workspace/inbox/a.jpg" to "2 MB")), "Received", "succeeded"))
        store.append("a", Turn("What flower is in the photo", "A rose", "succeeded"))
        store.setTitle("a", "photo")
        val hit = hits(store, "photo").hits.single()
        assertTrue(hit.inTitle)
        assertEquals("What flower is in the photo", hit.snippet)

        // when only one file was sent and the title is the file name, the file name is not repeated as a snippet
        store.append("b", Turn(AttachmentLines.compose("", listOf("/workspace/inbox/contract.pdf" to "20 KB")), "Received", "succeeded"))
        store.setTitle("b", "contract.pdf")
        assertEquals(null, hits(store, "contract").hits.single().snippet)
    }

    @Test fun findsBodyTextAcrossTurns() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Book tickets for me", "The captcha keeps failing", "failed"))
        store.append("b", Turn("Check weather", "Sunny tomorrow", "succeeded"))

        val found = hits(store, "captcha")
        assertEquals(listOf("a"), found.hits.map { it.id })
        assertFalse(found.hits.single().inTitle)
        assertNotNull(found.hits.single().snippet)
    }

    @Test fun searchesSteersAndAssistantAnswers() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Tickets", "Purchased", "succeeded", steers = listOf("Make it a window seat")))
        assertEquals(listOf("a"), ids(store, "window"))
        assertEquals(listOf("a"), ids(store, "Purchased"))
    }

    @Test fun everyTermMustAppearButTheyMayBeInDifferentPlaces() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Look up Hangzhou", "Lake is crowded", "succeeded"))
        store.append("b", Turn("Look up Hangzhou", "The weather is fine", "succeeded"))
        assertEquals(listOf("a"), ids(store, "Hangzhou Lake"))
        assertEquals(emptyList<String>(), ids(store, "Hangzhou Mountain"))
    }

    @Test fun ignoresCase() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Book a FLIGHT", "Done", "succeeded"))
        assertEquals(listOf("a"), ids(store, "flight"))
        assertEquals(listOf("a"), ids(store, "FLIGHT"))
    }

    @Test fun ranksTitleHitsBeforeBodyHits() {
        val store = ConversationStore(tmp.newFolder())
        store.append("title", Turn("Other", "Other", "succeeded"))
        store.rename("title", "Apple")
        store.append("body", Turn("Other", "Apple", "succeeded"))
        store.rename("body", "Banana")
        val all = store.list()
        val found = hits(store, "Apple", all)
        assertEquals("title", found.hits.first().id)
        assertTrue(found.hits.first().inTitle)
    }

    @Test fun newerWinsWhenScoresTie() {
        val store = ConversationStore(tmp.newFolder())
        store.append("old", Turn("Ask", "Both mention Grape", "succeeded"))
        store.append("new", Turn("Ask", "Both mention Grape", "succeeded"))
        val all = listOf(summary("old", "Ask", updatedAt = 1L), summary("new", "Ask", updatedAt = 2L))
        assertEquals(listOf("new", "old"), hits(store, "Grape", all).hits.map { it.id })
    }

    @Test fun pinnedBreaksTies() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Ask", "Apple", "succeeded"))
        store.append("b", Turn("Ask", "Apple", "succeeded"))
        val plain = summary("a", "Ask", updatedAt = 5L)
        val pinned = summary("b", "Ask", updatedAt = 5L, pinnedAt = 7L)
        assertEquals(listOf("b", "a"), hits(store, "Apple", listOf(plain, pinned)).hits.map { it.id })
    }

    @Test fun snippetKeepsContextAndMarksTruncation() {
        val store = ConversationStore(tmp.newFolder())
        val text = "Start" + "x".repeat(200) + "target" + "y".repeat(200)
        store.append("a", Turn("Ask", text, "succeeded"))
        val snippet = hits(store, "target").hits.single().snippet.orEmpty()
        assertTrue(snippet.contains("target"))
        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))
    }

    @Test fun snippetDoesNotRepeatTheTitleWhenTitleIsTheFirstMessage() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Buy milk", "OK", "succeeded"))
        store.rename("a", "Buy milk")
        assertNull(hits(store, "milk").hits.single().snippet)
    }

    @Test fun snippetDoesNotSplitEmoji() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Ask", "😀".repeat(60) + "target", "succeeded"))
        val snippet = hits(store, "target").hits.single().snippet.orEmpty()
        assertFalse(hasLoneSurrogate(snippet))
    }

    @Test fun draftWithoutFileMatchesTitleOnly() {
        val store = ConversationStore(tmp.newFolder())
        val draft = summary("draft", "Draft not sent yet", updatedAt = 0L)
        assertEquals(listOf("draft"), hits(store, "Draft", listOf(draft)).hits.map { it.id })
        assertEquals(emptyList<String>(), hits(store, "body text", listOf(draft)).hits.map { it.id })
    }

    @Test fun corruptFileDoesNotStopTitleSearch() {
        val dir = tmp.newFolder()
        File(dir, "a.json").writeText("{ not json")
        val store = ConversationStore(dir)
        val all = listOf(summary("a", "Broken chat", updatedAt = 1L))
        assertEquals(listOf("a"), hits(store, "Broken", all).hits.map { it.id })
        assertEquals(emptyList<String>(), hits(store, "body text", all).hits.map { it.id })
    }

    @Test fun cacheReReadsOnlyWhenUpdatedAtChanges() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Old question", "Old answer", "succeeded"))
        val stale = summary("a", "Old question", updatedAt = 1L)
        assertEquals(emptyList<String>(), hits(store, "New content", listOf(stale)).hits.map { it.id })

        store.append("a", Turn("New content", "New answer", "succeeded"))
        // an unchanged time keeps the cache (the cache key is updatedAt in the list, not the file itself)
        assertEquals(emptyList<String>(), hits(store, "New content", listOf(stale)).hits.map { it.id })
        val fresh = summary("a", "Old question", updatedAt = 2L)
        assertEquals(listOf("a"), hits(store, "New content", listOf(fresh)).hits.map { it.id })
    }

    @Test fun clearDropsCachedBodies() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Old question", "Old answer", "succeeded"))
        val stale = summary("a", "Old question", updatedAt = 1L)
        assertEquals(emptyList<String>(), hits(store, "New content", listOf(stale)).hits.map { it.id })

        store.append("a", Turn("New content", "New answer", "succeeded"))
        assertEquals(emptyList<String>(), hits(store, "New content", listOf(stale)).hits.map { it.id })
        store.search.clear()
        assertEquals(listOf("a"), hits(store, "New content", listOf(stale)).hits.map { it.id })
    }

    @Test fun emptyQueryMatchesNothing() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Ask", "Reply", "succeeded"))
        assertTrue(hits(store, "   ").hits.isEmpty())
        assertTrue(store.search.titleMatches("   ", store.list()).isEmpty())
    }

    @Test fun bodyHitsCarryTheMessageTarget() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Tickets", "Purchased", "succeeded", steers = listOf("Make it a window seat")))
        assertEquals(ChatTarget.Message(0, null), hits(store, "Tickets").hits.single().target)
        assertEquals(ChatTarget.Message(0, 0), hits(store, "window").hits.single().target)
        assertEquals(ChatTarget.Status(0), hits(store, "Purchased").hits.single().target)
    }

    @Test fun replyHitsCarryTheSteerReplyTarget() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Tickets", "Finished", "succeeded", steers = listOf("Make it a window seat"), finishedReplies = listOf("Changing it")))
        store.append("b", Turn("Cancel ticket", "Finished", "succeeded", steers = listOf("Never mind"), interruptedReplies = listOf("Interrupted reply")))
        assertEquals(ChatTarget.Reply(0, 0, interrupted = false), hits(store, "Changing it").hits.single().target)
        assertEquals(ChatTarget.Reply(0, 0, interrupted = true), hits(store, "Interrupted").hits.single().target)
    }

    @Test fun targetPointsAtTheTurnThatMatched() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("First round", "Answer one", "succeeded"))
        store.append("a", Turn("Second round", "Answer two", "succeeded"))
        store.append("a", Turn("Third round", "Answer three", "succeeded"))
        assertEquals(ChatTarget.Message(2, null), hits(store, "Third round").hits.single().target)
        assertEquals(ChatTarget.Status(1), hits(store, "Answer two").hits.single().target)
    }

    @Test fun titleOnlyHitsHaveNoTarget() {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("No such word in the body", "Answer", "succeeded"))
        store.rename("a", "Apple")
        assertNull(hits(store, "Apple").hits.single().target)
        assertNull(store.search.titleMatches("Apple", store.list()).single().target)
    }

    private fun hasLoneSurrogate(s: String): Boolean = s.withIndex().any { (i, c) ->
        (c.isHighSurrogate() && (i + 1 >= s.length || !s[i + 1].isLowSurrogate())) ||
            (c.isLowSurrogate() && (i == 0 || !s[i - 1].isHighSurrogate()))
    }
}
