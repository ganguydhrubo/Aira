package com.ganguydhrubo.aira.chat.ui

import org.junit.Rule
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.chat.BranchOrigin
import com.ganguydhrubo.aira.chat.ConversationSummary
import com.ganguydhrubo.aira.core.model.usage.DeepSeekCost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import com.ganguydhrubo.aira.settings.ui.SandboxCopy
import com.ganguydhrubo.aira.settings.ui.models.Page

class ChatCopyTest {
    @get:Rule val texts = PlainTexts()

    /** Recommended tasks are initialised only with alarms and schedule; the promo ones are hard-coded in the top cards, not in the recommended tasks. */
    @Test fun recommendationSeedsAreAlarmsAndSchedule() {
        assertEquals(listOf(ChatCopy.ExampleKind.Alarm, ChatCopy.ExampleKind.Schedule), ChatCopy.examples.map { it.kind })
        assertEquals(ChatCopy.examples.map { it.title to it.prompt }, ChatCopy.recommendationSeeds())
    }

    /** Top promo cards: three, the first is GitHub star, each has a title, a description and a prompt. */
    @Test fun promosStartWithGithubStar() {
        val promos = ChatCopy.promos
        assertEquals(3, promos.size)
        assertEquals(ChatCopy.ExampleKind.Web, promos.first().kind)
        assertTrue(promos.first().prompt.contains("https://github.com/ganguydhrubo/aira"))
        promos.forEach { assertTrue(it.title.isNotBlank() && it.prompt.isNotBlank() && !it.blurb.isNullOrBlank()) }
    }

    @Test fun taskCostShowsTwoDecimalPlaces() {
        assertEquals("Est. CN¥1.20", ChatTokensCopy.cost(DeepSeekCost("1.2", "1.2")))
        assertEquals("Est. CN¥0.00", ChatTokensCopy.cost(DeepSeekCost("0.001", "0.004")))
        assertEquals("Est. CN¥0.01–CN¥0.02", ChatTokensCopy.cost(DeepSeekCost("0.005", "0.015")))
    }

    /** Branch title: the suffix is added after the source title, total length at most 24; the source title is truncated, the suffix stays, an emoji is not cut in half. */
    @Test fun branchTitleKeepsTheSuffixWhenTruncating() {
        val suffix = " · Branch"
        val long = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val title = ChatCopy.branchTitle(long, suffix)
        assertTrue(title.endsWith(suffix))
        assertEquals(24, title.length)
        assertEquals("Short title$suffix", ChatCopy.branchTitle("Short title", suffix))
        val emoji = ChatCopy.branchTitle("😀".repeat(21), suffix)
        assertTrue(emoji.endsWith(suffix))
        assertFalse(emoji.dropLast(suffix.length).lastOrNull()?.isHighSurrogate() ?: false)
    }

    @Test fun titleIsTheFirstLineOfTheFirstMessage() {
        val first = Exchange("Check trains\n" + com.ganguydhrubo.aira.core.agent.AttachmentLines.line("/workspace/inbox/a.pdf", "1 KB"), emptyList(), ExchangeStatus.Working, live = true)
        assertEquals("Check trains", ChatCopy.title(listOf(first, first.copy(goal = "Check again"))))
        assertEquals("", ChatCopy.title(emptyList()))
        // Only an attachment was sent: the path is not used as the title
        assertEquals("Photo", ChatCopy.title(listOf(first.copy(goal = com.ganguydhrubo.aira.core.agent.AttachmentLines.line("/workspace/inbox/a.jpg", "1 KB")))))
        assertEquals("a.pdf", ChatCopy.plainTitle(com.ganguydhrubo.aira.core.agent.AttachmentLines.line("/workspace/inbox/a.pdf", "1 KB")))
        assertEquals(ScreenCopy.TAG, ChatCopy.plainTitle("[[screen:s1]]"))
        // Asked about a page in the browser: the page description is not used as the title
        val paged = com.ganguydhrubo.aira.core.agent.AttachedPage.compose(com.ganguydhrubo.aira.core.agent.AttachedPage.Page("https://a.example/", "Page"), "Pick one\nSecond line")
        assertEquals("Pick one", ChatCopy.plainTitle(paged))
    }

    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    @Test fun drawerListsRunningThenRecent() {
        val now = at(2026, 10, 27, 15)
        val all = listOf(
            ConversationSummary("a", "Sichuan food nearby", at(2026, 10, 27, 14)),
            ConversationSummary("b", "Tomorrow high-speed train ticket", at(2026, 10, 26)),
            ConversationSummary("c", "PDF key points", at(2026, 10, 26)),
        )
        val current = CurrentConversation("a", running = true, title = "Sichuan food nearby", subtitle = "Working in food delivery")
        val s = drawerSections(
            all, current, others = listOf("c", "d"), otherTitle = { if (it == "d") "Second task" else null },
            canSwitch = true, now = now, zone = zone,
        )
        assertEquals(listOf("a", "c", "d"), s.running.map { it.id })
        assertEquals(listOf("Sichuan food nearby", "PDF key points", "Second task"), s.running.map { it.title })
        assertEquals("Working in food delivery", s.running.first().subtitle)
        assertTrue(s.running.first().current)
        assertEquals(listOf("b"), s.recent.map { it.id })
        assertEquals("", s.recent.single().subtitle)
    }

    /** A pinned conversation is in the "Pinned" section, most recently pinned first, not repeated in "Recent"; one with a task running is listed only in progress (with a pin). */
    @Test fun drawerListsPinnedAboveRecent() {
        val all = listOf(
            ConversationSummary("a", "One", 40L),
            ConversationSummary("b", "Two", 30L, pinnedAt = 100L),
            ConversationSummary("c", "Three", 20L),
            ConversationSummary("d", "Four", 10L, pinnedAt = 200L),
            ConversationSummary("e", "Five", 5L, pinnedAt = 300L),
        )
        val s = drawerSections(all, CurrentConversation("a", false, "One", ""), others = listOf("e"), { null }, canSwitch = true, now = 0L, zone = zone)
        assertEquals(listOf("e"), s.running.map { it.id })
        assertTrue(s.running.single().pinned)
        assertEquals(listOf("d", "b"), s.pinned.map { it.id })
        assertTrue(s.pinned.all { it.pinned })
        assertEquals(listOf("a", "c"), s.recent.map { it.id })
        assertTrue(s.recent.none { it.pinned })
        // Unpin: back to its place in "Recent" ordered by modification time
        val unpinned = drawerSections(all.map { if (it.id == "b") it.copy(pinnedAt = null) else it }, CurrentConversation("a", false, "One", ""), emptyList(), { null }, true, 0L, zone)
        assertEquals(listOf("e", "d"), unpinned.pinned.map { it.id })
        assertEquals(listOf("a", "b", "c"), unpinned.recent.map { it.id })
    }

    /** A conversation started on a page in the browser: its sidebar row carries the site (drawn as a "Web" tag and the site name), both in the in-progress and recent sections. */
    @Test fun drawerMarksConversationsStartedFromAPage() {
        val page = com.ganguydhrubo.aira.chat.PageOrigin("https://shop.example.com/s?k=1", "shop.example.com", "Search")
        val all = listOf(ConversationSummary("a", "One", 0L, page = page), ConversationSummary("b", "Two", 0L), ConversationSummary("c", "Three", 0L, page = page))
        val s = drawerSections(all, CurrentConversation("x", false, "", ""), others = listOf("c"), { null }, canSwitch = true, now = 0L, zone = zone)
        assertEquals(listOf("shop.example.com", null), s.recent.map { it.site })
        assertEquals("shop.example.com", s.running.single().site)
    }

    /** A branched conversation carries a branch mark in the sidebar; an ordinary one does not. */
    @Test fun drawerMarksBranchedConversations() {
        val origin = BranchOrigin("parent", 1, afterTurn = true, at = 5L)
        val all = listOf(ConversationSummary("a", "One", 0L, branchOf = origin), ConversationSummary("b", "Two", 0L))
        val s = drawerSections(all, CurrentConversation("x", false, "", ""), emptyList(), { null }, canSwitch = true, now = 0L, zone = zone)
        assertEquals(listOf(true, false), s.recent.map { it.branch })
    }

    /** Task in progress, parallel off: only the current conversation can be tapped. */
    @Test fun drawerLocksOtherConversationsWhileBusy() {
        val all = listOf(ConversationSummary("a", "One", 0L), ConversationSummary("b", "Two", 0L))
        val s = drawerSections(all, CurrentConversation("a", false, "One", ""), emptyList(), { null }, canSwitch = false, now = 0L, zone = zone)
        assertEquals(listOf(true, false), s.recent.map { it.enabled })
        assertEquals(listOf(true, false), s.recent.map { it.current })
        // When the current conversation is not yet saved in the list (the first message was just sent) it is also listed in progress
        val fresh = drawerSections(emptyList(), CurrentConversation(null, true, "", "Processing"), emptyList(), { null }, false, 0L, zone)
        assertEquals("New chat", fresh.running.single().title)
        assertTrue(fresh.running.single().enabled)
    }

    /** Archived conversations do not go into pinned and recent; the one currently being viewed stays (with an archive mark), and ones still running a task are still listed in progress. */
    @Test fun drawerHidesArchivedExceptCurrentAndRunning() {
        val all = listOf(
            ConversationSummary("a", "One", 30L),
            ConversationSummary("b", "Two", 20L, archivedAt = 5L),
            ConversationSummary("c", "Three", 10L, archivedAt = 6L),
            ConversationSummary("d", "Four", 5L, archivedAt = 7L),
        )
        val s = drawerSections(all, CurrentConversation("a", false, "One", ""), others = listOf("d"), { null }, canSwitch = true, now = 0L, zone = zone)
        assertEquals(listOf("d"), s.running.map { it.id })
        assertTrue(s.running.single().archived)
        assertEquals(listOf("a"), s.recent.map { it.id })
        assertTrue(s.recent.none { it.archived })
        // The one being viewed is the archived one: it stays, otherwise there is no telling where you are
        val cur = drawerSections(all, CurrentConversation("b", false, "Two", ""), emptyList(), { null }, canSwitch = true, now = 0L, zone = zone)
        assertEquals(listOf("a", "b"), cur.recent.map { it.id })
        assertTrue(cur.recent.last().archived)
        assertTrue(cur.recent.last().current)
        // When nothing is archived, none is missing
        val plain = drawerSections(all.map { it.copy(archivedAt = null) }, CurrentConversation("a", false, "One", ""), emptyList(), { null }, true, 0L, zone)
        assertEquals(listOf("a", "b", "c", "d"), plain.recent.map { it.id })
    }

    /** The multi-select tick range follows the view: in the normal sidebar the listed conversations, in the archive view the archived ones; a draft has no id and cannot be ticked. */
    @Test fun drawerSelectableIdsFollowTheView() {
        val sections = DrawerSections(
            running = listOf(DrawerConversation("a", "One", "", running = true, current = true, enabled = true)),
            recent = listOf(
                DrawerConversation("b", "Two", "", running = false, current = false, enabled = true),
                DrawerConversation(null, "New conversation", "", running = false, current = false, enabled = true),
            ),
        )
        val archived = listOf(DrawerConversation("c", "Three", "", running = false, current = false, enabled = true, archived = true))
        assertEquals(setOf("a", "b"), drawerSelectableIds(sections, archived, archivedView = false))
        assertEquals(setOf("c"), drawerSelectableIds(sections, archived, archivedView = true))
    }

    /** Search filter: all includes archived, unarchived / archived each take one side; deleted ones are not searched. */
    @Test fun drawerSearchCandidatesFilterByArchiveState() {
        val all = listOf(
            ConversationSummary("a", com.ganguydhrubo.aira.core.agent.AttachmentLines.line("/workspace/inbox/a.pdf", "1 KB"), 3L),
            ConversationSummary("b", "Two", 2L, archivedAt = 1L),
            ConversationSummary("c", "Three", 1L),
        )
        val deleted = setOf("c")
        assertEquals(listOf("a", "b"), drawerSearchCandidates(all, deleted, SearchArchiveFilter.All).map { it.id })
        assertEquals(listOf("a"), drawerSearchCandidates(all, deleted, SearchArchiveFilter.Active).map { it.id })
        assertEquals(listOf("b"), drawerSearchCandidates(all, deleted, SearchArchiveFilter.Archived).map { it.id })
        // The title is still what the sidebar shows (attachment line removed)
        assertEquals("a.pdf", drawerSearchCandidates(all, deleted, SearchArchiveFilter.All).first().title)
    }

    private fun archivedRow(id: String, archivedAt: Long) =
        DrawerConversation(id, id, "", running = false, current = false, enabled = true, archived = true, archivedAt = archivedAt)

    /** The archive view groups by archive time: this week (counted from Monday), this month, earlier; those with no archive time go to earlier, none is lost. */
    @Test fun archiveViewGroupsByWeekMonthAndOlder() {
        val now = at(2026, 11, 12, 15) // Thursday
        val rows = listOf(
            archivedRow("a", at(2026, 11, 12, 9)),
            archivedRow("b", at(2026, 11, 9, 20)),
            archivedRow("c", at(2026, 11, 2)),
            archivedRow("d", at(2026, 9, 30)),
        )
        val groups = archiveGroups(rows, now, zone)
        assertEquals(listOf(ArchivePeriod.ThisWeek, ArchivePeriod.ThisMonth, ArchivePeriod.Earlier), groups.map { it.period })
        assertEquals(listOf("a", "b"), groups[0].rows.map { it.id })
        assertEquals(listOf("c"), groups[1].rows.map { it.id })
        assertEquals(listOf("d"), groups[2].rows.map { it.id })
        val unknown = archiveGroups(
            listOf(DrawerConversation("e", "Five", "", running = false, current = false, enabled = true, archived = true)),
            now, zone,
        )
        assertEquals(listOf(ArchivePeriod.Earlier), unknown.map { it.period })
    }

    /** One line says how long ago it was archived: archived today is "Archived today", the rest "Archived N days ago". */
    @Test fun archivedAgoSaysTodayOrDays() {
        val now = at(2026, 11, 12, 15)
        assertEquals("Archived today", archivedAgo(at(2026, 11, 12, 9), now, zone))
        assertEquals("Archived 3 days ago", archivedAgo(at(2026, 11, 9, 15), now, zone))
        assertEquals("Archived 40 days ago", archivedAgo(at(2026, 10, 3, 15), now, zone))
        assertEquals("This week", archivePeriodLabel(ArchivePeriod.ThisWeek))
        assertEquals("This month", archivePeriodLabel(ArchivePeriod.ThisMonth))
        assertEquals("Earlier", archivePeriodLabel(ArchivePeriod.Earlier))
    }

    @Test fun greetingFollowsTheTimeOfDay() {
        assertEquals("Good morning", ChatCopy.greeting(7))
        assertEquals("Good afternoon", ChatCopy.greeting(12))
        assertEquals("Good afternoon", ChatCopy.greeting(15))
        assertEquals("Good evening", ChatCopy.greeting(20))
        assertEquals("Up late", ChatCopy.greeting(2))
        assertEquals("Up late", ChatCopy.greeting(23))
    }

    @Test fun clockLabel() {
        assertEquals("0:00", ChatCopy.clock(0))
        assertEquals("0:24", ChatCopy.clock(24_900))
        assertEquals("12:05", ChatCopy.clock(725_000))
        assertEquals("1:02:03", ChatCopy.clock(3_723_000))
        assertEquals("0:00", ChatCopy.clock(-5))
    }

    @Test fun subtitleSaysWhatIsGoingOn() {
        val working = Exchange("x", emptyList(), ExchangeStatus.Working, live = true)
        assertEquals("Working" to ChatCopy.Tone.Accent, ChatCopy.subtitle(working, null))
        assertEquals("Working in Settings" to ChatCopy.Tone.Accent, ChatCopy.subtitle(working, "Settings"))
        assertEquals("Waiting for you" to ChatCopy.Tone.Warn, ChatCopy.subtitle(working.copy(status = ExchangeStatus.NeedsInput("?", null)), null))
        assertEquals("Waiting for you" to ChatCopy.Tone.Warn, ChatCopy.subtitle(working.copy(status = ExchangeStatus.Paused("why")), null))
        assertEquals("Waiting for you to unlock" to ChatCopy.Tone.Warn, ChatCopy.subtitle(working.copy(status = ExchangeStatus.WaitingUnlock), null))
        assertNull(ChatCopy.subtitle(working.copy(status = ExchangeStatus.Done("OK", null)), "Settings"))
        assertNull(ChatCopy.subtitle(null, null))
    }

    @Test fun progressLineSaysPausedWhileWaitingForYou() {
        val ex = Exchange("x", emptyList(), ExchangeStatus.Working, live = true, line = "Sort by rating")
        assertEquals("Sort by rating", ChatCopy.progressLine(ex))
        assertEquals("Paused", ChatCopy.progressLine(ex.copy(status = ExchangeStatus.NeedsTakeover("login", "Log in"))))
        assertEquals("Paused", ChatCopy.progressLine(ex.copy(status = ExchangeStatus.NeedsConfirmation("t", "b", 1))))
        assertEquals("Paused", ChatCopy.progressLine(ex.copy(status = ExchangeStatus.WaitingUnlock)))
        assertEquals("Working", ChatCopy.progressLine(ex.copy(line = "", waitingForModel = true)))
    }

    @Test fun placeholderFollowsTheComposer() {
        assertEquals(ChatCopy.EMPTY_PROMPT, ChatCopy.placeholder(ComposerMode.Idle, hasHistory = false))
        assertEquals("Say something more…", ChatCopy.placeholder(ComposerMode.Idle, hasHistory = true))
        assertEquals("Answer Aira’s question", ChatCopy.placeholder(ComposerMode.Answer, hasHistory = true))
        assertEquals("Add or change details…", ChatCopy.placeholder(ComposerMode.Busy, hasHistory = true))
    }

    @Test fun drawerSectionsGroupsProjectChatsAndIncludesThemInSelectableIds() {
        val p1 = com.ganguydhrubo.aira.chat.Project(id = "p1", name = "Research")
        val p2 = com.ganguydhrubo.aira.chat.Project(id = "p2", name = "Empty project")
        val all = listOf(
            ConversationSummary("c-p1-recent", "Regular member", 10L, projectId = p1.id),
            ConversationSummary("c-p1-pinned", "Pinned member", 5L, pinnedAt = 99L, projectId = p1.id),
            ConversationSummary("c-solo", "Standalone chat", 20L),
            ConversationSummary("c-orphan", "Chat of a deleted project", 15L, projectId = "missing"),
        )
        val s = drawerSections(
            all,
            CurrentConversation(null, false, "", ""),
            emptyList(),
            { null },
            canSwitch = true,
            now = 0L,
            zone = zone,
            projects = listOf(p1, p2),
        )
        assertEquals(2, s.projects.size)
        assertEquals(listOf("c-p1-pinned", "c-p1-recent"), s.projects[0].rows.map { it.id })
        assertEquals(listOf("Research", "Research"), s.projects[0].rows.map { it.projectName })
        assertEquals(emptyList<String>(), s.projects[1].rows.map { it.id })
        assertEquals(listOf("c-solo", "c-orphan"), s.recent.map { it.id })
        assertEquals(setOf("c-p1-pinned", "c-p1-recent", "c-solo", "c-orphan"), drawerSelectableIds(s, emptyList(), archivedView = false))
    }

    @Test fun sandboxCopyMarksProjectWorkspacesDistinctly() {
        val projectWs = com.ganguydhrubo.aira.cap.sandbox.WorkspaceUsage(
            dirName = "p-proj1", conversationId = null, title = "Aira development", bytes = 1024L, busy = false, projectId = "proj1",
        )
        val chatWs = com.ganguydhrubo.aira.cap.sandbox.WorkspaceUsage(
            dirName = "c-chat1", conversationId = "chat1", title = "Small talk", bytes = 512L, busy = false, projectId = null,
        )
        assertEquals("Project · Aira development", SandboxCopy.workspaceTitle(projectWs))
        assertEquals("Small talk", SandboxCopy.workspaceTitle(chatWs))
    }
}
