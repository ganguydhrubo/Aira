package com.ganguydhrubo.aira.chat.ui


import com.ganguydhrubo.aira.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.background
import com.ganguydhrubo.aira.chat.DeleteBatch
import com.ganguydhrubo.aira.chat.Project
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape

import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.chat.ConversationSearch
import com.ganguydhrubo.aira.settings.Prerequisites
import androidx.compose.ui.geometry.Rect
import com.ganguydhrubo.aira.ui.components.AiraLogo
import com.ganguydhrubo.aira.ui.components.lazyListScrollbar
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.ui.theme.WordmarkWeight

/**
 * Sidebar: slides out from the start edge together with the chat card. Top is the logo and status; navigation entries; in the middle in-progress (the section title leads to the "Background screens" page) and recent conversations; at the very bottom settings and about side by side.
 * Opening and closing is handled by the outer drawer; this only lays out the content and hands clicks to callbacks.
 */
@Composable
fun ChatDrawer(
    check: Prerequisites.Check,
    sections: DrawerSections,
    canSwitch: Boolean,
    /** Text in the search box; when non-empty the sidebar shows search results and the entry area gives way to them. */
    query: String = "",
    onQueryChange: (String) -> Unit = {},
    /** Result of the current query; [DrawerSearch.searching] is true while the search is not finished. */
    search: DrawerSearch? = null,
    /** The search box is shown only when there are conversations to search. */
    canSearch: Boolean = false,
    /** Archive filter for search results: all / unarchived only / archived only. */
    searchFilter: SearchArchiveFilter = SearchArchiveFilter.All,
    onSearchFilterChange: (SearchArchiveFilter) -> Unit = {},
    onNew: () -> Unit,
    onPersonal: () -> Unit = {},
    onPlans: () -> Unit = {},
    onMemory: () -> Unit = {},
    onBrowser: () -> Unit = {},
    onTeach: () -> Unit = {},
    onCalls: () -> Unit = {},
    onScreens: () -> Unit = {},
    onSettings: () -> Unit,
    onOpen: (DrawerConversation) -> Unit,
    onAbout: () -> Unit = {},
    /** A new version is available: "About Aira" gets a red dot. */
    aboutDot: Boolean = false,
    /** Long press on a saved conversation: shows the action menu in place (pin, rename, delete); carries the row position and size in the window. */
    onActions: (DrawerConversation, Rect) -> Unit = { _, _ -> },
    /** Multi-select mode: a checkbox appears at the left of each row, tapping a row toggles it; the bottom turns into "N selected / Select all / Delete". */
    selecting: Boolean = false,
    selected: Set<String> = emptySet(),
    onExitSelect: () -> Unit = {},
    onToggleSelect: (DrawerConversation) -> Unit = {},
    onSelectAll: () -> Unit = {},
    onDeleteSelected: () -> Unit = {},
    /** "Unarchive" after multi-select in the archive view; not used in the normal sidebar. */
    onUnarchiveSelected: () -> Unit = {},
    /** "Archive" after multi-select in the normal sidebar; not used in the archive view. */
    onArchiveSelected: () -> Unit = {},
    /** Progress and result of bulk delete; shown at the bottom, cleared from outside a few seconds after it finishes. */
    deleteBatch: DeleteBatch? = null,
    /** Result of bulk archive; shown at the bottom, cleared from outside after a few seconds. */
    archiveBatch: ArchiveBatch? = null,
    /** The conversation just archived; the bottom shows "Undo", cleared from outside after a few seconds. */
    archiveUndo: ArchiveUndo? = null,
    onUndoArchive: () -> Unit = {},
    /** Conversations listed in the archive view; newest archived first. */
    archived: List<DrawerConversation> = emptyList(),
    /** Viewing the archive view: the list switches to archived conversations, the search box and navigation entries are hidden. */
    archivedView: Boolean = false,
    onOpenArchive: () -> Unit = {},
    onExitArchive: () -> Unit = {},
    showProjectsSection: Boolean = false,
    collapsedProjects: Set<String> = emptySet(),
    onToggleProject: (String) -> Unit = {},
    onNewProject: () -> Unit = {},
    onNewInProject: (String) -> Unit = {},
    onProjectActions: (Project, Rect) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    containerColor: Color = AiraTheme.colors.bg,
    permanent: Boolean = false,
    onShowScreen: (() -> Unit)? = null,
) {
    val c = AiraTheme.colors
    // Selectable are the saved conversations currently listed in the sidebar (the current unsaved draft has no id and cannot be deleted); in the archive view, the archived ones
    val selectableIds = remember(sections, archived, archivedView) {
        drawerSelectableIds(sections, archived, archivedView)
    }
    val selectedCount = selected.count { it in selectableIds }
    val allSelected = selectableIds.isNotEmpty() && selectedCount == selectableIds.size
    // While searching, hide a few entries and give the height to results; restored as before after clearing. The search box is above the entries, so its position does not jump
    val searchActive = canSearch && !selecting && !archivedView && query.isNotBlank()
    Column(
        modifier.fillMaxHeight().then(if (permanent) Modifier else Modifier.widthIn(max = DrawerWidth)).fillMaxWidth()
            .background(containerColor)
            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.navigationBars))
            .testTag("drawer"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AiraLogo(32.dp, corner = 9.dp)
            Text("Aira", Modifier.weight(1f), style = AiraType.Title.copy(fontWeight = WordmarkWeight), color = c.ink)
            // New conversation goes right of the title; hidden while searching, multi-selecting, archiving
            if (!searchActive && !selecting && !archivedView) NewConversationButton(canSwitch, onNew)
            // Multi-select starts from the long-press menu; once in, this turns into "Cancel", and the back key also exits
            if (selecting) HeaderAction(stringResource(R.string.cancel), "drawer-select-cancel", c.ink2, onExitSelect)
        }
        if (!searchActive && !selecting && !archivedView) {
            // Three main abilities stay at the top; the rest are in settings
            DrawerShortcuts(onBrowser, onTeach, onCalls, Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            if (permanent) onShowScreen?.let {
                Column(Modifier.padding(horizontal = 12.dp)) { NavEntry(AiraIcons.Screens, stringResource(R.string.screens_preview), onClick = it) }
            }
        }
        if (canSearch && !selecting && !archivedView) {
            DrawerSearchField(query, onQueryChange, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp))
        }
        // While searching, below the search box filter by archive state; the archive view has no search, so no such row either
        if (searchActive) SearchArchiveFilterRow(searchFilter, onSearchFilterChange)
        // When the sidebar is closed the list has only its last item; when open, conversations are inserted before it and the list stays at the bottom on the old item. When the top item changes, return to the top
        val list = rememberLazyListState()
        val first = when {
            archivedView -> "h-archive"
            searchActive -> "h-search"
            sections.running.isNotEmpty() -> "h-running"
            showProjectsSection -> "h-projects"
            sections.pinned.isNotEmpty() -> "h-pinned"
            sections.recent.isNotEmpty() -> "h-recent"
            else -> "end"
        }
        LaunchedEffect(first) { list.requestScrollToItem(0) }
        val terms = remember(query) { ConversationSearch.termsOf(query) }
        // The archive view groups by this week / this month / earlier; groups follow the list too
        val archiveGrouping = remember(archived) { archiveGroups(archived, System.currentTimeMillis()) }
        LazyColumn(Modifier.fillMaxWidth().weight(1f).lazyListScrollbar(list), state = list) {
            if (searchActive) {
                item("h-search") { SectionLabel(stringResource(R.string.drawer_search_results)) }
                if (!canSwitch) {
                    item("search-busy") {
                        Text(
                            stringResource(R.string.drawer_busy), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 6.dp),
                            style = AiraType.Hint, color = c.ink3,
                        )
                    }
                }
                // Show a hint throughout the body scan; also when title hits are already listed, meaning results will be completed
                if (search?.searching != false) item("searching") { SearchHint(stringResource(R.string.drawer_searching)) }
                items(search?.hits.orEmpty(), key = { "s-${it.id}" }) {
                // With "archived only" every row is archived so no mark is needed; other filters mark collapsed conversations with a small archive icon
                    ConversationEntry(it, onOpen, onActions, terms, showArchivedMark = searchFilter != SearchArchiveFilter.Archived, showProjectMark = true)
                }
                if (search != null && !search.searching && search.hits.isEmpty()) {
                    item("search-empty") { SearchEmpty(query) }
                }
                if (search?.truncated == true) {
                    item("search-more") { SearchHint(stringResource(R.string.drawer_search_truncated, ConversationSearch.MAX_HITS)) }
                }
            } else if (archivedView) {
                item("h-archive") { ArchiveHeader(archived.size, onExitArchive) }
                if (archived.isEmpty()) item("archive-empty") { ArchiveEmpty() }
                archiveGrouping.forEach { group ->
                    item("h-archive-${group.period.name}") { SectionLabel(archivePeriodLabel(group.period)) }
                    items(group.rows, key = { "a-${it.id}" }) {
                        ConversationEntry(
                            it, onOpen, onActions, showArchivedMark = false, showProjectMark = true,
                            selecting = selecting, selected = it.id in selected, onToggleSelect = onToggleSelect,
                        )
                    }
                }
            } else {
                if (sections.running.isNotEmpty()) {
                // The right of the "In progress" section leads to the "Background screens" page: see which app each running task is using, live view
                    item("h-running") { RunningLabel(onScreens) }
                    items(sections.running, key = { "r-${it.id}" }) {
                        ConversationEntry(it, onOpen, onActions, selecting = selecting, selected = it.id in selected, onToggleSelect = onToggleSelect, showProjectMark = true)
                    }
                }
                if (showProjectsSection) {
                    item("h-projects") { ProjectsHeader(enabled = canSwitch, onNewProject = onNewProject) }
                    sections.projects.forEach { group ->
                        val collapsed = group.project.id in collapsedProjects
                        item("proj-h-${group.project.id}") {
                            ProjectGroupHeader(
                                project = group.project,
                                count = group.rows.size,
                                collapsed = collapsed,
                                canCreate = canSwitch,
                                onToggle = { onToggleProject(group.project.id) },
                                onNewChat = { onNewInProject(group.project.id) },
                                onActions = { bounds -> onProjectActions(group.project, bounds) },
                            )
                        }
                        if (!collapsed) {
                            if (group.rows.isEmpty()) {
                                item("proj-empty-${group.project.id}") {
                                    Text(
                                        stringResource(R.string.drawer_project_empty),
                                        Modifier.padding(start = 36.dp, end = 20.dp, top = 2.dp, bottom = 6.dp),
                                        style = AiraType.Hint, color = c.ink3,
                                    )
                                }
                            } else {
                                items(group.rows, key = { "proj-${group.project.id}-${it.id}" }) {
                                    ConversationEntry(
                                        it, onOpen, onActions, selecting = selecting, selected = it.id in selected,
                                        onToggleSelect = onToggleSelect,
                                    )
                                }
                            }
                        }
                    }
                }
                // The note about being unable to switch conversations goes above the first saved conversation (pinned or recent)
                val busyNote: LazyListScope.() -> Unit = {
                    if (!canSwitch) {
                        item("busy") {
                            Text(
                                stringResource(R.string.drawer_busy), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 6.dp),
                                style = AiraType.Hint, color = c.ink3,
                            )
                        }
                    }
                }
                if (sections.pinned.isNotEmpty()) {
                    item("h-pinned") { SectionLabel(stringResource(R.string.drawer_pinned)) }
                    busyNote()
                    items(sections.pinned, key = { "p-${it.id}" }) {
                        ConversationEntry(
                            it, onOpen, onActions, selecting = selecting, selected = it.id in selected,
                            onToggleSelect = onToggleSelect,
                        )
                    }
                }
                if (sections.recent.isNotEmpty()) {
                    item("h-recent") { SectionLabel(stringResource(R.string.drawer_recent)) }
                    if (sections.pinned.isEmpty()) busyNote()
                    items(sections.recent, key = { "c-${it.id}" }) {
                        ConversationEntry(
                            it, onOpen, onActions, selecting = selecting, selected = it.id in selected,
                            onToggleSelect = onToggleSelect,
                        )
                    }
                }
            }
            if (!searchActive && !selecting && !archivedView && archived.isNotEmpty()) {
                item("archive-entry") { ArchiveEntry(archived.size, onOpenArchive) }
            }
            item("end") { Box(Modifier.height(12.dp)) }
        }
        // Bulk delete progress / result stays at the bottom for a few seconds
        deleteBatch?.let { DeleteStatusBar(it) }
        archiveBatch?.let { ArchiveStatusBar(it) }
        if (!selecting) archiveUndo?.let { ArchiveUndoBar(it, onUndoArchive) }
        if (selecting) {
            SelectBar(selectedCount, allSelected, onSelectAll, archivedView, onArchiveSelected, onUnarchiveSelected, onDeleteSelected)
        } else {
                // Settings is fixed at the bottom-left of the sidebar; on the right an "Update" with red dot appears only when a new version exists, tapping it opens "About Aira"
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp).testTag("drawer-footer"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SettingsEntry(onSettings)
                // Right side: "Update" when a new version exists, otherwise the current status
                if (aboutDot) NavEntry(AiraIcons.Refresh, stringResource(R.string.drawer_update), Modifier, dot = true, onClick = onAbout)
                else {
                    val (state, ok) = readiness(check)
                    Row(
                        Modifier.height(46.dp).padding(horizontal = 12.dp).testTag("drawer-status"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(Modifier.size(6.dp).background(if (ok) c.ok else c.warnSolid, CircleShape))
                        Text(state, style = AiraType.Hint, color = if (ok) c.ink3 else c.warn)
                    }
                }
            }
        }
    }
}
