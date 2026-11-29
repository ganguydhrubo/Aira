package com.ganguydhrubo.aira.chat.ui


import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.chat.Project
import com.ganguydhrubo.aira.i18n.trPlural

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.ganguydhrubo.aira.chat.ConversationHit
import com.ganguydhrubo.aira.chat.ConversationSummary
import com.ganguydhrubo.aira.settings.Prerequisites
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle as DateTextStyle
import java.time.temporal.TemporalAdjusters
import com.ganguydhrubo.aira.i18n.uiLocale

/** One conversation in the sidebar. [id] null means the current conversation not yet saved in the conversation list. */
data class DrawerConversation(
    val id: String?,
    val title: String,
    val subtitle: String,
    val running: Boolean,
    val current: Boolean,
    val enabled: Boolean,
    /** Time of last change (written at the right of the title); empty when not yet saved in the conversation list. */
    val time: String = "",
    /** Pinned: a small pin before the title, "Unpin" in the long-press menu. */
    val pinned: Boolean = false,
    /** Conversation started on a page in the browser: that site (host name), with a small "Web" tag after the title; null otherwise. */
    val site: String? = null,
    /** Branched from another conversation: a small branch icon before the title. */
    val branch: Boolean = false,
    /** Archived: a small box icon before the title, "Unarchive" in the long-press menu. */
    val archived: Boolean = false,
    /** Already saved in the conversation list (has a conversation file); false for a draft that has not been spoken in, which cannot be archived. */
    val saved: Boolean = true,
    /** Time of archiving; the archive view groups by it and computes "archived N days ago". */
    val archivedAt: Long? = null,
    /** The search result hit the body: after opening the conversation, jump to this message; null when only the title matched. */
    val target: ChatTarget? = null,
    /** Id of the project group it belongs to; null when it belongs to no project. */
    val projectId: String? = null,
    /** Name of the project group it belongs to (so the archived, search and in-progress lists can show the membership directly). */
    val projectName: String? = null,
)

/** Result of one bulk archive: how many were archived, how many were left alone because a task is running or it is the current conversation. */
data class ArchiveBatch(val archived: Int, val skipped: Int)

/** The one just archived: the bottom gives a few seconds of "Undo". */
data class ArchiveUndo(val id: String, val title: String)

/** Time buckets in the archive view: archived this week, earlier this month, earlier. */
enum class ArchivePeriod { ThisWeek, ThisMonth, Earlier }

/** One group in the archive view. [rows] keeps the order passed in (newest archived first). */
data class ArchiveGroup(val period: ArchivePeriod, val rows: List<DrawerConversation>)

/** One project group in the sidebar and its member conversations. */
data class DrawerProjectGroup(val project: Project, val rows: List<DrawerConversation>)

/** Conversation sections in the sidebar: in progress, project groups, pinned, recent. */
data class DrawerSections(
    val running: List<DrawerConversation>,
    val recent: List<DrawerConversation>,
    val pinned: List<DrawerConversation> = emptyList(),
    val projects: List<DrawerProjectGroup> = emptyList(),
)

/** Conversations that multi-select can tick: in the normal sidebar the ones listed now; in the archive view the collapsed ones. Rows without an id cannot be ticked. */
fun drawerSelectableIds(
    sections: DrawerSections,
    archived: List<DrawerConversation>,
    archivedView: Boolean,
): Set<String> =
    if (archivedView) archived.mapNotNull { it.id }.toSet()
    else (sections.running + sections.pinned + sections.recent + sections.projects.flatMap { it.rows }).mapNotNull { it.id }.toSet()

/** Search candidates: deleted ones are not searched on the spot; then filtered by archive state, and with "all" archived ones are also searched (result rows carry an archive mark). */
internal fun drawerSearchCandidates(
    all: List<ConversationSummary>,
    deleted: Set<String>,
    filter: SearchArchiveFilter,
): List<ConversationSummary> =
    all.asSequence()
        .filter { it.id !in deleted }
        .filter {
            when (filter) {
                SearchArchiveFilter.All -> true
                SearchArchiveFilter.Active -> it.archivedAt == null
                SearchArchiveFilter.Archived -> it.archivedAt != null
            }
        }
        .map { it.copy(title = ChatCopy.plainTitle(it.title)) }
        .toList()

/** Raw hits from search; before display they are turned into sidebar rows by the current pin, running state and time. */
internal data class SearchOutcome(
    val query: String,
    val hits: List<ConversationHit>,
    val searching: Boolean,
    val truncated: Boolean = false,
)

/** How the current conversation looks in the sidebar: whether a task is running, the title, the subtitle (what is being done). */
data class CurrentConversation(val id: String?, val running: Boolean, val title: String, val subtitle: String)

/**
 * Three sections of the sidebar: "In progress" is the current conversation (when it has a task) and other conversations with a task running; "Pinned" is the other pinned conversations, most recently pinned first;
 * "Recent" is the remaining conversations, most recently changed first. Each conversation appears in only one section: a pinned conversation with a task running is listed in progress (with a pin), and returns to pinned when it finishes.
 * Archived conversations do not go into pinned and recent, but are still listed in progress while a task runs; the one currently being viewed stays even if archived, so people know where they are.
 * When [canSwitch] is false (task running, parallel off) only the current conversation can be tapped.
 */
fun drawerSections(
    all: List<ConversationSummary>,
    current: CurrentConversation,
    others: List<String>,
    otherTitle: (String) -> String?,
    canSwitch: Boolean,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    projects: List<Project> = emptyList(),
): DrawerSections {
    val byId = all.associateBy { it.id }
    val projectNames = projects.associate { it.id to it.name }
    fun timeOf(id: String?) = byId[id]?.takeIf { it.updatedAt != 0L }?.let { conversationTime(it.updatedAt, now, zone) }.orEmpty()
    fun pinned(id: String?) = byId[id]?.pinnedAt != null
    fun archived(id: String?) = byId[id]?.archivedAt != null
    fun saved(id: String?) = byId[id]?.updatedAt?.let { it != 0L } ?: false
    fun projectOf(id: String?) = byId[id]?.projectId?.takeIf { it in projectNames }
    val running = buildList {
        if (current.running) {
            val pid = projectOf(current.id)
            add(DrawerConversation(current.id, current.title.ifBlank { tr(R.string.chat_new) }, current.subtitle, true, true, true, time = timeOf(current.id), pinned = pinned(current.id), site = byId[current.id]?.page?.host, branch = byId[current.id]?.branchOf != null, archived = archived(current.id), saved = saved(current.id), projectId = pid, projectName = pid?.let(projectNames::get)))
        }
        others.filter { it != current.id }.distinct().forEach { id ->
            val title = (byId[id]?.title ?: otherTitle(id))?.let(ChatCopy::plainTitle)?.ifBlank { null } ?: tr(R.string.drawer_running_task)
            val pid = projectOf(id)
            add(DrawerConversation(id, title, tr(R.string.drawer_running), running = true, current = false, enabled = canSwitch, time = timeOf(id), pinned = pinned(id), site = byId[id]?.page?.host, branch = byId[id]?.branchOf != null, archived = archived(id), saved = saved(id), projectId = pid, projectName = pid?.let(projectNames::get)))
        }
    }
    val runningIds = running.mapNotNull { it.id }.toSet()
    fun entry(s: ConversationSummary): DrawerConversation =
        drawerEntry(s, current.id, canSwitch, running = s.id in runningIds, time = timeOf(s.id), projectName = s.projectId?.let(projectNames::get))
    // Archived conversations are not in the main list; the one currently being viewed is an exception, otherwise after opening an archived conversation you would not know where you are
    val rest = all.filter { it.id !in runningIds && (it.archivedAt == null || it.id == current.id) }
    val grouped = rest.filter { it.projectId != null && it.projectId in projectNames }.groupBy { it.projectId!! }
    val projectGroups = projects.map { project ->
        val rows = grouped[project.id].orEmpty()
            .sortedWith(compareByDescending<ConversationSummary> { it.pinnedAt != null }.thenByDescending { it.pinnedAt ?: 0L }.thenByDescending { it.updatedAt })
            .map(::entry)
        DrawerProjectGroup(project, rows)
    }
    val standalone = rest.filter { it.projectId == null || it.projectId !in projectNames }
    val pinnedRows = standalone.filter { it.pinnedAt != null }.sortedByDescending { it.pinnedAt }.map(::entry)
    val recent = standalone.asSequence().filter { it.pinnedAt == null }.take(MAX_RECENT).map(::entry).toList()
    return DrawerSections(running, recent, pinnedRows, projectGroups)
}

/** How one conversation looks in the sidebar: shared by the sidebar list and search results, so the rules in the two places do not drift apart. */
internal fun drawerEntry(
    s: ConversationSummary,
    currentId: String?,
    canSwitch: Boolean,
    running: Boolean,
    time: String,
    subtitle: String = "",
    target: ChatTarget? = null,
    projectName: String? = null,
): DrawerConversation {
    val isCurrent = s.id == currentId
    return DrawerConversation(
        s.id, ChatCopy.plainTitle(s.title), subtitle, running, isCurrent, canSwitch || isCurrent, time,
        pinned = s.pinnedAt != null, site = s.page?.host, branch = s.branchOf != null,
        archived = s.archivedAt != null, saved = s.updatedAt != 0L, archivedAt = s.archivedAt, target = target,
        projectId = s.projectId, projectName = projectName,
    )
}

/** Time of a conversation: today shows the time, yesterday shows "Yesterday", within a week the weekday, this year the month and day, earlier includes the year. */
fun conversationTime(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val t = Instant.ofEpochMilli(at).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day: LocalDate = t.toLocalDate()
    val days = today.toEpochDay() - day.toEpochDay()
    return when {
        days <= 0L -> "%d:%02d".format(t.hour, t.minute)
        days == 1L -> tr(R.string.drawer_yesterday)
        days < 7L -> t.dayOfWeek.getDisplayName(DateTextStyle.SHORT, uiLocale())
        day.year == today.year -> tr(R.string.date_month_day, day.monthValue, day.month.getDisplayName(DateTextStyle.SHORT, uiLocale()), day.dayOfMonth)
        else -> tr(R.string.date_year_month_day, day.year, day.monthValue, day.month.getDisplayName(DateTextStyle.SHORT, uiLocale()), day.dayOfMonth)
    }
}

/** Which bucket the archive time falls in: this week (counted from Monday), earlier this month, earlier. */
fun archivePeriod(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): ArchivePeriod {
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    return when {
        !day.isBefore(weekStart) -> ArchivePeriod.ThisWeek
        day.year == today.year && day.month == today.month -> ArchivePeriod.ThisMonth
        else -> ArchivePeriod.Earlier
    }
}

/** The archive view groups by time bucket; those with no archive time go to "Earlier" so none are lost. Empty groups do not appear. */
fun archiveGroups(
    rows: List<DrawerConversation>,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): List<ArchiveGroup> =
    ArchivePeriod.values().mapNotNull { period ->
        val group = rows.filter {
            (it.archivedAt?.let { at -> archivePeriod(at, now, zone) } ?: ArchivePeriod.Earlier) == period
        }
        if (group.isEmpty()) null else ArchiveGroup(period, group)
    }

/** Group title: this week / this month / earlier. */
fun archivePeriodLabel(period: ArchivePeriod): String = tr(
    when (period) {
        ArchivePeriod.ThisWeek -> R.string.drawer_archive_this_week
        ArchivePeriod.ThisMonth -> R.string.drawer_archive_this_month
        ArchivePeriod.Earlier -> R.string.drawer_archive_earlier
    }
)

/** "Archived 3 days ago"; archived today says "Archived today". */
fun archivedAgo(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = (today.toEpochDay() - day.toEpochDay()).coerceAtLeast(0L).toInt()
    return if (days == 0) tr(R.string.drawer_archived_today)
    else trPlural(R.plurals.drawer_archived_days_ago, days, days)
}

/** The status line under the Aira name at the top of the sidebar, and whether it is good (green dot) or needs attention (orange dot). */
fun readiness(check: Prerequisites.Check): Pair<String, Boolean> = when {
    !check.canStartTask -> tr(R.string.chat_cannot_start) to false
    !check.phoneReady -> tr(R.string.drawer_phone_not_ready) to false
    else -> tr(R.string.all_ready) to true
}

private const val MAX_RECENT = 50
