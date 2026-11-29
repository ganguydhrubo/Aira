package com.ganguydhrubo.aira.proactive

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.phone.a11y.launchableApps
import com.ganguydhrubo.aira.core.proactive.ContactRelation
import com.ganguydhrubo.aira.core.proactive.ContactType
import com.ganguydhrubo.aira.core.proactive.DayDigest
import com.ganguydhrubo.aira.core.proactive.DigestLine
import com.ganguydhrubo.aira.core.proactive.DigestNote
import com.ganguydhrubo.aira.core.proactive.DigestPool
import com.ganguydhrubo.aira.core.proactive.LearnLevel
import com.ganguydhrubo.aira.core.proactive.NoticeJournal
import com.ganguydhrubo.aira.core.proactive.ObservedContact
import com.ganguydhrubo.aira.core.proactive.ObservedTopic
import com.ganguydhrubo.aira.core.proactive.SpanDigest
import com.ganguydhrubo.aira.core.proactive.SpanKind
import com.ganguydhrubo.aira.core.proactive.TopicKind
import com.ganguydhrubo.aira.core.proactive.TopicPool
import com.ganguydhrubo.aira.core.proactive.TriageGate
import com.ganguydhrubo.aira.core.proactive.TriageTarget
import com.ganguydhrubo.aira.core.model.usage.ProactiveBudget
import com.ganguydhrubo.aira.ui.components.EmptyNote
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.AiraDialog
import com.ganguydhrubo.aira.ui.components.PageBackground
import com.ganguydhrubo.aira.ui.components.PageScaffold
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.TopBar
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraRadius
import com.ganguydhrubo.aira.ui.theme.AiraSpace
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The level pages inside "What Aira knows". At the top is the index (the stack is empty): one row each for days, weeks and months, and one entry each for topics, contacts and clearing.
 * Going down: the sentences of one day ([Day]), one week or one month ([Span]); further down the basis of one sentence ([DayLine], [SpanLine]) and the raw notification text
 * of the period of one segment-digest sentence ([Note]).
 *
 * Identified by stable things (which day, which week, which sentence, the sentence id), not by position in the list: the data below can change at any time (redo, deletes passed upward, expiry).
 * When the thing pointed at is gone, it falls back one level ([KnowData.valid]), so a delete never lands on "another item now in that position".
 */
internal sealed interface KnowPage {
    data object Topics : KnowPage
    data object Contacts : KnowPage
    data object Clear : KnowPage
    data class Day(val day: Long) : KnowPage
    data class Span(val kind: SpanKind, val start: Long) : KnowPage
    /** A sentence in a daily digest: see the segment digests it is based on. */
    data class DayLine(val day: Long, val line: DigestLine) : KnowPage
    /** A sentence in a weekly or monthly digest: see which days or weeks it came from. */
    data class SpanLine(val kind: SpanKind, val start: Long, val line: DigestLine) : KnowPage
    /** One segment-digest sentence: see the raw notification text of its period. */
    data class Note(val id: String) : KnowPage
}

/** The digests stored for this page (the current values of those runtime flows), and what is computed from them: what the index lists, and whether the thing a page points at still exists. */
internal class KnowData(
    val today: Long,
    /** New digests can be made now (master switch and "Daily message digest" both on, model confirmed): today, this week and this month each get a row even when they have nothing yet. */
    val canMake: Boolean,
    val notes: List<DigestNote>,
    val days: List<DayDigest>,
    val weeks: List<SpanDigest>,
    val months: List<SpanDigest>,
) {
    fun spans(kind: SpanKind): List<SpanDigest> = if (kind == SpanKind.Week) weeks else months

    fun current(kind: SpanKind): Long = if (kind == SpanKind.Week) DigestPool.weekOf(today) else DigestPool.monthOf(today)

    fun day(day: Long): DayDigest? = days.firstOrNull { it.day == day }

    fun span(kind: SpanKind, start: Long): SpanDigest? = spans(kind).firstOrNull { it.start == start }

    /** The days listed in the index under "Daily", newest first: those with a daily digest, and those still having segment digests (the digest was not made yet, or was deleted, but the sentences remain), plus today when it can be made. */
    fun dayKeys(): List<Long> =
        (days.map { it.day } + notes.map { it.day } + if (canMake) listOf(today) else emptyList()).distinct().sortedDescending()

    /** What the index lists under "Weekly" and "Monthly", newest first: the stored ones, plus this week (month) when it can be made. */
    fun spanKeys(kind: SpanKind): List<Long> =
        (spans(kind).map { it.start } + if (canMake) listOf(current(kind)) else emptyList()).distinct().sortedDescending()

    fun valid(page: KnowPage): Boolean = when (page) {
        KnowPage.Topics, KnowPage.Contacts, KnowPage.Clear -> true
        is KnowPage.Day -> page.day in dayKeys()
        is KnowPage.Span -> page.start in spanKeys(page.kind)
        is KnowPage.DayLine -> day(page.day)?.lines?.contains(page.line) == true
        is KnowPage.SpanLine -> span(page.kind, page.start)?.lines?.contains(page.line) == true
        is KnowPage.Note -> notes.any { it.id == page.id }
    }
}

/** What every level page needs: the data, how names are made, how dates are written, going down a level and back up. */
private class KnowUi(
    val runtime: ProactiveRuntime,
    val data: KnowData,
    val removedDays: Set<Long>,
    val removedSpans: Set<Pair<SpanKind, Long>>,
    val label: (String) -> String,
    val dayText: (Long) -> String,
    val monthText: (Long) -> String,
    val dateFormat: java.text.DateFormat,
    val timeFormat: java.text.DateFormat,
    /** The reason "Digest so far" cannot be done even if tapped now; null when it can be done. */
    val blockedNote: String?,
    val listState: (KnowPage) -> LazyListState,
    val open: (KnowPage) -> Unit,
    val up: () -> Unit,
) {
    /** A monthly digest covers the weeks that ended in this month, which differ from the calendar month by a few days: write the days it actually covers. */
    fun cover(month: Long): String = DigestPool.monthCover(month).let { "${dayText(it.first)} – ${dayText(it.last)}" }

    fun spanName(kind: SpanKind, start: Long): String =
        if (kind == SpanKind.Week) "${dayText(start)} – ${dayText(start + 6)}" else "${monthText(start)} (${cover(start)})"

    fun time(fromMs: Long, toMs: Long): String {
        val from = timeFormat.format(java.util.Date(fromMs))
        val to = timeFormat.format(java.util.Date(toMs))
        return if (to == from) from else "$from–$to"
    }

    fun noteSub(n: DigestNote): String = listOfNotNull(label(n.packageName), n.title, time(n.fromMs, n.toMs)).joinToString(" · ")

    fun apps(line: DigestLine): String = line.apps.joinToString(" · ") { label(it) }
}

/**
 * Proactive > "What Aira knows": the digested content and its deletion. Several levels ([KnowPage]): first an index page, tapping in lists the sentences,
 * and tapping a sentence shows what it was written from. The settings are all on the previous page ([ProactiveScreen]); this page shows what is stored regardless of the switches (it stays when off),
 * and only the "Digest so far" rows need the switch on and the model confirmed.
 * Sentences, summaries, topic names, names and raw notification text all come from elsewhere (written by the model from notifications, or taken from notifications) and are all shown as plain text.
 *
 * Stored items can number in the hundreds (tens to a hundred segment-digest sentences a day, hundreds of topics and contacts each): the index page has only a dozen rows, the long lists are one level down,
 * rendered on demand one row per item ([LazyPage], [card]).
 */
@Composable
fun ProactiveLearnScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as AiraApp
    val runtime = app.proactive
    val enabled by runtime.enabled.collectAsState()
    val state by runtime.learnState.collectAsState()
    val topics by runtime.learnTopics.collectAsState()
    val topicsBlocked by runtime.learnTopicsBlocked.collectAsState()
    val removedSpans by runtime.learnDigestRemoved.collectAsState()
    val removedDays by runtime.learnDigestRemovedDays.collectAsState()
    val consent by runtime.consent.collectAsState()
    val level by runtime.learnLevel.collectAsState()
    val limit by runtime.triageLimit.collectAsState()
    val digestOn by runtime.learnDigest.collectAsState()
    val notes by runtime.learnDigestNotes.collectAsState()
    val days by runtime.learnDigestDays.collectAsState()
    val weeks by runtime.learnDigestWeeks.collectAsState()
    val months by runtime.learnDigestMonths.collectAsState()
    val contactsView by runtime.learnContactsView.collectAsState()
    val contacts = contactsView.contacts
    var editRelation by remember { mutableStateOf<ObservedContact?>(null) }
    var merging by remember { mutableStateOf<ObservedTopic?>(null) }
    // The model config and usage ledger are touched only while the proactive feature is on (same as the proactive page); topics and deletion work even when off
    var usageTick by remember { mutableStateOf(0) }
    val budgetOut = remember(enabled, state, limit, usageTick) {
        if (!enabled) false else runtime.triageUsage().let { (tokens, calls) ->
            ProactiveBudget.exhausted(tokens, calls, limit) != null
        }
    }
    if (enabled) {
        val version by remember { runtime.usageVersion() }.collectAsState()
        LaunchedEffect(version) { usageTick++ }
    }

    var target by remember { mutableStateOf<TriageTarget?>(null) }
    var targetRead by remember { mutableStateOf(0) }
    LaunchedEffect(enabled, consent, targetRead) { target = if (enabled) runtime.triageTarget() else null }
    LifecycleResumeEffect(Unit) {
        targetRead++
        // On opening (returning to) this page, read the topic pool and tidy it
        runtime.onLearn { open() }
        onPauseOrDispose {}
    }
    var confirmClearAll by remember { mutableStateOf(false) }
    var confirmClearApp by remember { mutableStateOf<String?>(null) }
    var labels by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(Unit) {
        labels = withContext(Dispatchers.IO) {
            runCatching { launchableApps(app.packageManager, app.packageName) }.getOrDefault(emptyList()).toMap()
        }
    }
    fun label(pkg: String) = labels[pkg] ?: pkg
    val dateFormat = remember { android.text.format.DateFormat.getMediumDateFormat(context) }
    val timeFormat = remember { android.text.format.DateFormat.getTimeFormat(context) }
    // "Nov 9", "November 2026": written by the system language and calendar (the system's own formatter; its pattern is not fed to another formatter)
    val dayFormat = remember { android.icu.text.DateFormat.getInstanceForSkeleton("MMMd", java.util.Locale.getDefault()) }
    val monthFormat = remember { android.icu.text.DateFormat.getInstanceForSkeleton("yMMMM", java.util.Locale.getDefault()) }
    fun dayText(epochDay: Long): String = dayFormat.format(java.util.Date(java.time.LocalDate.ofEpochDay(epochDay).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()))
    fun monthText(epochDay: Long): String = monthFormat.format(java.util.Date(java.time.LocalDate.ofEpochDay(epochDay).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()))
    val gate = TriageGate.of(enabled, consent, target)
    // What was already digested stays when the switch is off (only no new ones are made). The "Digest so far" rows are given only when they can really be done
    val canMake = enabled && digestOn && gate == TriageGate.Ready
    val blockedNote = makeBlocked(budgetOut, state.status)?.let { stringResource(it) }
    val today = java.time.LocalDate.now().toEpochDay()
    val data = remember(today, canMake, notes, days, weeks, months) { KnowData(today, canMake, notes, days, weeks, months) }

    // The stack going down one level at a time (empty is the index). Levels whose target is gone are not shown, and are removed from the stack
    var stack by remember { mutableStateOf(listOf<KnowPage>()) }
    val shown = stack.dropLastWhile { !data.valid(it) }
    LaunchedEffect(shown, stack) { if (shown != stack) stack = shown }
    // Where each level's page was scrolled to: still there when coming back from a lower level; dropped once that level leaves the stack
    val indexScroll = rememberScrollState()
    val listStates = remember { HashMap<KnowPage, LazyListState>() }
    LaunchedEffect(shown) { listStates.keys.retainAll(shown.toSet()) }
    val up = { if (shown.isEmpty()) onBack() else stack = shown.dropLast(1) }
    // Back first goes up one level; only at the index does it leave this page
    BackHandler(onBack = up)
    var moreDays by remember { mutableStateOf(false) }
    var moreWeeks by remember { mutableStateOf(false) }
    var moreMonths by remember { mutableStateOf(false) }

    val ui = KnowUi(
        runtime, data, removedDays, removedSpans, ::label, ::dayText, ::monthText, dateFormat, timeFormat, blockedNote,
        listState = { listStates.getOrPut(it) { LazyListState() } },
        open = { stack = shown + it },
        up = up,
    )
    when (val page = shown.lastOrNull()) {
        null -> IndexPage(
            ui, indexScroll, topics.size, contacts.size,
            moreDays, { moreDays = true }, moreWeeks, { moreWeeks = true }, moreMonths, { moreMonths = true },
        )
        is KnowPage.Day -> DayPage(ui, page)
        is KnowPage.Span -> SpanPage(ui, page)
        is KnowPage.DayLine -> DayLinePage(ui, page)
        is KnowPage.SpanLine -> SpanLinePage(ui, page)
        is KnowPage.Note -> NotePage(ui, page)
        KnowPage.Topics -> TopicsPage(ui, topics, level, state.status == LearnStatus.StoreUnavailable) { merging = it }
        KnowPage.Contacts -> ContactsPage(ui, contacts, topics) { editRelation = it }
        KnowPage.Clear -> ClearPage(
            ui, remember(topics, contacts, notes, days, weeks, months, state.journalApps, labels) {
                clearableApps(topics, contacts, notes, days, weeks + months, state.journalApps).sortedBy { label(it).lowercase() }
            },
            topicsBlocked, contactsView.blocked, { confirmClearAll = true }, { confirmClearApp = it },
        )
    }

    if (confirmClearAll) {
        AiraDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text(stringResource(R.string.proactive_learn_clear_all)) },
            text = { Text(stringResource(R.string.proactive_learn_clear_all_body)) },
            confirmButton = {
                TextButton({
                    runtime.onLearn { clearAll() }
                    confirmClearAll = false
                }) { Text(stringResource(R.string.proactive_learn_delete)) }
            },
            dismissButton = { TextButton({ confirmClearAll = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    editRelation?.let { c ->
        // The relation is set by the user: lists a few relations and "Not sure"; "Hand back to Aira to judge" clears what the user set
        AiraDialog(
            onDismissRequest = { editRelation = null },
            title = { Text(stringResource(R.string.proactive_learn_relation_title, c.name)) },
            text = {
                Column {
                    ContactRelation.entries.forEach { r ->
                        TextButton({
                            runtime.onLearn { setContactRelation(c.id, r) }
                            editRelation = null
                        }) { Text(stringResource(relationLabel(r)) + if (c.userRelation == r) " ✓" else "") }
                    }
                    if (c.userRelation != null) {
                        TextButton({
                            runtime.onLearn { setContactRelation(c.id, null) }
                            editRelation = null
                        }) { Text(stringResource(R.string.proactive_learn_relation_reset)) }
                    }
                }
            },
            // Tapping an item sets it and closes, so there is only a "Cancel" button. It must go on confirmButton: AiraDialog always draws that slot,
            // and on dismissButton a blue button with no text would appear beside it (the same approach as the dialog for changing the category in "App access")
            confirmButton = { TextButton({ editRelation = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    merging?.let { t ->
        // Merge this topic into another: lists the other topics (similar names first), and tapping one merges it and closes. A merge cannot be split, and the dialog says so.
        // There can be hundreds of topics: the list has a limited height and scrolls.
        // The order is computed once when the dialog opens: while it is open the topic pool changes (a batch is digested, a notification is opened), and if it re-sorted with it,
        // the row the finger landed on might already be another topic, and one tap merges it, irreversibly. A topic that disappears midway is removed from the list
        val order = remember(t.id) { TopicPool.mergeCandidates(t, topics, System.currentTimeMillis()).map { it.id } }
        val others = remember(order, topics) { topics.associateBy { it.id }.let { now -> order.mapNotNull(now::get) } }
        AiraDialog(
            onDismissRequest = { merging = null },
            title = { Text(stringResource(R.string.proactive_learn_topic_merge_title, t.label)) },
            text = {
                Column {
                    Text(stringResource(R.string.proactive_learn_topic_merge_body))
                    LazyColumn(Modifier.heightIn(max = 320.dp).testTag("merge_targets")) {
                        items(others, key = { it.id }) { other ->
                            TextButton({
                                runtime.onLearn { mergeTopic(t.id, other.id) }
                                merging = null
                            }) { Text(other.label + " · " + stringResource(kindLabel(other.kind))) }
                        }
                    }
                }
            },
            // Only a "Cancel" button, on confirmButton (same as the dialog for changing the relation above)
            confirmButton = { TextButton({ merging = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    confirmClearApp?.let { pkg ->
        AiraDialog(
            onDismissRequest = { confirmClearApp = null },
            title = { Text(stringResource(R.string.proactive_learn_clear_app, label(pkg))) },
            text = { Text(stringResource(R.string.proactive_learn_clear_app_body, label(pkg))) },
            confirmButton = {
                TextButton({
                    runtime.onLearn { clearApp(pkg) }
                    confirmClearApp = null
                }) { Text(stringResource(R.string.proactive_learn_delete)) }
            },
            dismissButton = { TextButton({ confirmClearApp = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// ---- Page skeleton: long lists rendered on demand, one row per item ----

/** A list rendered on demand under the top bar with back (same spacing as [PageScaffold], but it does not draw all rows at once). */
@Composable
private fun LazyPage(title: String, onBack: () -> Unit, state: LazyListState, content: LazyListScope.() -> Unit) {
    PageBackground {
        Column(Modifier.fillMaxSize()) {
            TopBar(title, AiraIcons.Back, onBack, stringResource(R.string.back))
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars),
                state = state,
                contentPadding = PaddingValues(start = AiraSpace.Page, end = AiraSpace.Page, top = AiraSpace.S4, bottom = AiraSpace.S24),
                content = content,
            )
        }
    }
}

/** The items in one card: rows ([row], with dividers) and notes ([note], without). */
private class CardRows {
    class Entry(val key: String?, val isRow: Boolean, val content: @Composable (first: Boolean) -> Unit)

    val entries = ArrayList<Entry>()

    /** [key]: what this row points at (a sentence id and the like), so it is recognised as the same row when the list changes; without it, by position. [first]: no other row is in this card before it. */
    fun row(key: String? = null, content: @Composable (first: Boolean) -> Unit) {
        entries += Entry(key, true, content)
    }

    fun note(content: @Composable () -> Unit) {
        entries += Entry(null, false) { content() }
    }
}

/** When a card is split into lazily loaded rows, the corner radius of each row: rounded on top for the first row, rounded at the bottom for the last. */
private fun cardRowShape(i: Int, n: Int): RoundedCornerShape {
    val r = AiraRadius.Card
    return RoundedCornerShape(
        topStart = if (i == 0) r else 0.dp, topEnd = if (i == 0) r else 0.dp,
        bottomStart = if (i == n - 1) r else 0.dp, bottomEnd = if (i == n - 1) r else 0.dp,
    )
}

/**
 * One grouped card in the lazy list (looks like [GroupCard], split into one row per item). [id] must not repeat within this page.
 * A repeated key in the list crashes, so if a row's own key happens to repeat (two identical ids in the stored data) it falls back to position.
 */
private fun LazyListScope.card(id: String, build: CardRows.() -> Unit) {
    val entries = CardRows().apply(build).entries
    if (entries.isEmpty()) return
    val firstRow = entries.indexOfFirst { it.isRow }
    val seen = HashSet<String>()
    val keys = entries.mapIndexed { i, e -> e.key?.let { "$id/k:$it" }?.takeIf(seen::add) ?: "$id/#$i" }
    itemsIndexed(entries, key = { i, _ -> keys[i] }, contentType = { _, e -> if (e.isRow) 1 else 0 }) { i, e ->
        Box(
            Modifier.fillMaxWidth().padding(bottom = if (i == entries.lastIndex) 12.dp else 0.dp)
                .clip(cardRowShape(i, entries.size)).background(AiraTheme.colors.surface),
        ) { e.content(i == firstRow) }
    }
}

private fun LazyListScope.label(id: String, text: @Composable () -> String) {
    item(key = "label:$id", contentType = 2) { GroupLabel(text()) }
}

// ---- Index ----

/** The small text line of one digest on the index: the summary if there is one; if not (old ones, or cleared) "N sentences - which apps"; one with no sentence at all gets [empty]. */
@Composable
private fun digestSub(ui: KnowUi, brief: String, lines: List<DigestLine>, empty: Int): String = when {
    lines.isEmpty() -> stringResource(empty)
    brief.isNotEmpty() -> brief
    else -> (listOf(stringResource(R.string.proactive_know_lines, lines.size)) + lines.flatMap { it.apps }.distinct().take(3).map(ui.label)).joinToString(" · ")
}

@Composable
private fun dayTitle(ui: KnowUi, day: Long): String = when (day) {
    ui.data.today -> stringResource(R.string.proactive_learn_day_today)
    ui.data.today - 1 -> stringResource(R.string.proactive_learn_day_yesterday)
    else -> ui.dayText(day)
}

@Composable
private fun daySub(ui: KnowUi, day: Long): String {
    val d = ui.data.day(day)
    val count = ui.data.notes.count { it.day == day }
    return when {
        d != null -> digestSub(ui, d.brief, d.lines, R.string.proactive_learn_day_nothing)
        day in ui.removedDays -> stringResource(R.string.proactive_know_removed)
        count > 0 -> stringResource(R.string.proactive_know_pending, count)
        else -> stringResource(R.string.proactive_learn_empty)
    }
}

@Composable
private fun spanTitle(ui: KnowUi, kind: SpanKind, start: Long): String = when {
    start != ui.data.current(kind) -> ui.spanName(kind, start)
    kind == SpanKind.Week -> stringResource(R.string.proactive_learn_week_this)
    else -> stringResource(R.string.proactive_learn_month_this)
}

@Composable
private fun spanSub(ui: KnowUi, kind: SpanKind, start: Long): String {
    val d = ui.data.span(kind, start)
    return when {
        d != null -> digestSub(ui, d.brief, d.lines, R.string.proactive_learn_span_nothing)
        (kind to start) in ui.removedSpans -> stringResource(R.string.proactive_know_removed)
        else -> stringResource(R.string.proactive_learn_empty)
    }
}

/** The index lists a few rows first, and earlier ones expand on a tap (up to thirty-odd rows for days and twenty-odd for weeks: no need for lazy loading, but no need to show everything at once either). */
private const val INDEX_DAYS = 7
private const val INDEX_WEEKS = 4
private const val INDEX_MONTHS = 3

@Composable
private fun IndexPage(
    ui: KnowUi, scroll: ScrollState, topics: Int, contacts: Int,
    moreDays: Boolean, onMoreDays: () -> Unit, moreWeeks: Boolean, onMoreWeeks: () -> Unit, moreMonths: Boolean, onMoreMonths: () -> Unit,
) {
    PageScaffold(stringResource(R.string.proactive_learn_title), ui.up, scrollState = scroll) {
        @Composable
        fun <T> section(title: Int, keys: List<T>, shown: Int, more: Boolean, onMore: () -> Unit, row: @Composable (T, Boolean) -> Unit) {
            if (keys.isEmpty()) return
            GroupLabel(stringResource(title))
            GroupCard {
                val visible = if (more) keys else keys.take(shown)
                visible.forEachIndexed { i, k -> row(k, i == 0) }
                if (visible.size < keys.size) {
                    ListRow(null, stringResource(R.string.proactive_know_older, keys.size - visible.size), onClick = onMore)
                }
            }
        }
        section(R.string.proactive_know_days, ui.data.dayKeys(), INDEX_DAYS, moreDays, onMoreDays) { day, first ->
            ListRow(null, dayTitle(ui, day), daySub(ui, day), first = first, onClick = { ui.open(KnowPage.Day(day)) }) { RowChevron() }
        }
        for (kind in SpanKind.entries) {
            val week = kind == SpanKind.Week
            section(
                if (week) R.string.proactive_know_weeks else R.string.proactive_know_months, ui.data.spanKeys(kind),
                if (week) INDEX_WEEKS else INDEX_MONTHS, if (week) moreWeeks else moreMonths, if (week) onMoreWeeks else onMoreMonths,
            ) { start, first ->
                ListRow(null, spanTitle(ui, kind, start), spanSub(ui, kind, start), first = first, onClick = { ui.open(KnowPage.Span(kind, start)) }) { RowChevron() }
            }
        }
        GroupLabel(stringResource(R.string.proactive_learn_topics))
        GroupCard {
            ListRow(
                null, stringResource(R.string.proactive_know_topics), stringResource(R.string.proactive_know_count, topics),
                first = true, onClick = { ui.open(KnowPage.Topics) },
            ) { RowChevron() }
            ListRow(
                null, stringResource(R.string.proactive_learn_contacts), stringResource(R.string.proactive_know_count, contacts),
                onClick = { ui.open(KnowPage.Contacts) },
            ) { RowChevron() }
        }
        GroupCard {
            ListRow(null, stringResource(R.string.proactive_know_clear), first = true, onClick = { ui.open(KnowPage.Clear) }) { RowChevron() }
        }
    }
}

// ---- One day: the sentences of the daily digest, and the segment digests of that day ----

@Composable
private fun DayPage(ui: KnowUi, page: KnowPage.Day) {
    val day = page.day
    val isToday = day == ui.data.today
    val d = ui.data.day(day)
    val mine = remember(ui.data.notes, day) { ui.data.notes.filter { it.day == day }.sortedByDescending { it.toMs } }
    val canMake = isToday && ui.data.canMake
    val title = if (isToday || day == ui.data.today - 1) dayTitle(ui, day) else stringResource(R.string.proactive_learn_day_of, ui.dayText(day))
    LazyPage(title, ui.up, ui.listState(page)) {
        card("digest") {
            dayNote(d, day in ui.removedDays, isToday, ui.data.canMake)?.let { text -> note { EmptyNote(stringResource(text)) } }
            d?.lines?.forEach { line ->
                row { first -> ListRow(null, line.text, ui.apps(line), first = first, onClick = { ui.open(KnowPage.DayLine(day, line)) }) { RowChevron() } }
            }
            // This day had too many sentences to fit them all in: say so, this digest was not written from all of them
            if (d != null && d.leftOut > 0) note { EmptyNote(stringResource(R.string.proactive_learn_left_out, d.leftOut)) }
            if (canMake) row { first ->
                val made = d?.let { stringResource(R.string.proactive_learn_day_made, ui.timeFormat.format(java.util.Date(it.madeAtMs))) }
                // Budget used up and the like: tapping could not send anyway, so state the reason and give no button (if it could still be tapped, nothing would happen)
                ListRow(
                    null, stringResource(R.string.proactive_learn_day_make), ui.blockedNote ?: made, first = first,
                    onClick = if (ui.blockedNote != null) null else ({ ui.runtime.onLearn { digestToday() } }),
                ) {
                    if (ui.blockedNote == null) TextButton({ ui.runtime.onLearn { digestToday() } }, Modifier.testTag("proactive-learn-day-make")) {
                        Text(stringResource(R.string.proactive_learn_day_make_action))
                    }
                }
            }
            if (d != null) row { first ->
                ListRow(null, stringResource(R.string.proactive_learn_delete), first = first, onClick = { ui.runtime.onLearn { deleteDay(day) } })
            }
        }
        label("notes") {
            if (isToday) stringResource(R.string.proactive_learn_digest_today) else stringResource(R.string.proactive_learn_digest_of, ui.dayText(day))
        }
        card("notes") {
            if (mine.isEmpty()) note {
                EmptyNote(stringResource(if (isToday) R.string.proactive_learn_digest_empty else R.string.proactive_know_notes_gone))
            }
            mine.forEach { n -> row(n.id) { first -> NoteRow(ui, n, first) } }
        }
    }
}

/** One segment-digest sentence: tap to see the raw notification text of its period; delete on the right. */
@Composable
private fun NoteRow(ui: KnowUi, n: DigestNote, first: Boolean) {
    ListRow(null, n.text, ui.noteSub(n), first = first, onClick = { ui.open(KnowPage.Note(n.id)) }) {
        TextButton({ ui.runtime.onLearn { deleteNote(n.id) } }) { Text(stringResource(R.string.proactive_learn_delete)) }
    }
}

// ---- One week, one month ----

@Composable
private fun SpanPage(ui: KnowUi, page: KnowPage.Span) {
    val kind = page.kind
    val start = page.start
    val isWeek = kind == SpanKind.Week
    val current = start == ui.data.current(kind)
    val d = ui.data.span(kind, start)
    val canMake = current && ui.data.canMake
    val title = when {
        current && isWeek -> stringResource(R.string.proactive_learn_week_this)
        current -> stringResource(R.string.proactive_learn_month_this) + " (${ui.cover(start)})"
        else -> stringResource(if (isWeek) R.string.proactive_learn_week_of else R.string.proactive_learn_month_of, ui.spanName(kind, start))
    }
    LazyPage(title, ui.up, ui.listState(page)) {
        card("digest") {
            spanNote(d, (kind to start) in ui.removedSpans, kind, canMake)?.let { text -> note { EmptyNote(stringResource(text)) } }
            d?.lines?.forEach { line ->
                // Under each sentence, write which days it covers (weekly digest) and which apps it came from
                val sub = ((if (isWeek) line.days.sorted().map(ui.dayText) else emptyList()) + line.apps.map(ui.label)).joinToString(" · ")
                row { first -> ListRow(null, line.text, sub, first = first, onClick = { ui.open(KnowPage.SpanLine(kind, start, line)) }) { RowChevron() } }
            }
            if (d != null && d.leftOut > 0) note { EmptyNote(stringResource(R.string.proactive_learn_left_out, d.leftOut)) }
            if (canMake) row { first ->
                val made = d?.let {
                    val at = java.util.Date(it.madeAtMs)
                    stringResource(R.string.proactive_learn_day_made, ui.dateFormat.format(at) + " " + ui.timeFormat.format(at))
                }
                val make = { ui.runtime.onLearn { if (isWeek) digestWeek() else digestMonth() } }
                ListRow(
                    null, stringResource(if (isWeek) R.string.proactive_learn_week_make else R.string.proactive_learn_month_make),
                    ui.blockedNote ?: made, first = first, onClick = if (ui.blockedNote != null) null else make,
                ) {
                    if (ui.blockedNote == null) TextButton(make, Modifier.testTag("proactive-learn-${kind.name.lowercase()}-make")) {
                        Text(stringResource(R.string.proactive_learn_day_make_action))
                    }
                }
            }
            if (d != null) row { first ->
                ListRow(null, stringResource(R.string.proactive_learn_delete), first = first, onClick = { ui.runtime.onLearn { deleteSpan(kind, start) } })
            }
        }
        // The days of this week (the weeks of this month): while this one is not made yet, what already exists in that period can be seen from here too
        if (isWeek) {
            val inWeek = ui.data.dayKeys().filter { DigestPool.weekOf(it) == start }
            if (inWeek.isNotEmpty()) {
                label("days") { stringResource(R.string.proactive_know_days) }
                card("days") {
                    inWeek.forEach { day ->
                        row(day.toString()) { first ->
                            ListRow(null, dayTitle(ui, day), daySub(ui, day), first = first, onClick = { ui.open(KnowPage.Day(day)) }) { RowChevron() }
                        }
                    }
                }
            }
        } else {
            val inMonth = ui.data.spanKeys(SpanKind.Week).filter { DigestPool.monthOfWeek(it) == start }
            if (inMonth.isNotEmpty()) {
                label("weeks") { stringResource(R.string.proactive_know_weeks) }
                card("weeks") {
                    inMonth.forEach { w ->
                        row(w.toString()) { first ->
                            ListRow(null, spanTitle(ui, SpanKind.Week, w), spanSub(ui, SpanKind.Week, w), first = first, onClick = { ui.open(KnowPage.Span(SpanKind.Week, w)) }) { RowChevron() }
                        }
                    }
                }
            }
        }
    }
}

// ---- The basis of one sentence ----

/** Which segment-digest sentences a sentence in the daily digest was written from (the sentence records their ids; segment digests are kept only eight days, and expired or deleted ones are given as a count). */
@Composable
private fun DayLinePage(ui: KnowUi, page: KnowPage.DayLine) {
    val line = page.line
    val found = remember(ui.data.notes, line) { ui.data.notes.filter { it.id in line.notes }.sortedBy { it.fromMs } }
    val gone = line.notes.size - found.size
    LazyPage(stringResource(R.string.proactive_know_basis), ui.up, ui.listState(page)) {
        label("line") { stringResource(R.string.proactive_know_basis_line) }
        card("line") { row { first -> ListRow(null, line.text, ui.apps(line), first = first) } }
        label("notes") { stringResource(R.string.proactive_know_basis_notes) }
        card("notes") {
            if (found.isEmpty()) note { EmptyNote(stringResource(R.string.proactive_know_basis_none)) }
            found.forEach { n -> row(n.id) { first -> NoteRow(ui, n, first) } }
            if (found.isNotEmpty() && gone > 0) note { EmptyNote(stringResource(R.string.proactive_know_basis_gone, gone)) }
        }
    }
}

/**
 * Which days or weeks a sentence in a weekly or monthly digest came from: the sentence records only "which days (weeks)", not which sentence among them, so tapping goes to the page of that day (week).
 * One that has expired or been deleted gets just one line and cannot be tapped.
 */
@Composable
private fun SpanLinePage(ui: KnowUi, page: KnowPage.SpanLine) {
    val line = page.line
    val isWeek = page.kind == SpanKind.Week
    LazyPage(stringResource(R.string.proactive_know_basis), ui.up, ui.listState(page)) {
        label("line") { stringResource(R.string.proactive_know_basis_line) }
        card("line") { row { first -> ListRow(null, line.text, ui.apps(line), first = first) } }
        label("from") { stringResource(if (isWeek) R.string.proactive_know_basis_days else R.string.proactive_know_basis_weeks) }
        card("from") {
            val from = (if (isWeek) line.days else line.weeks).distinct().sorted()
            if (from.isEmpty()) note { EmptyNote(stringResource(R.string.proactive_know_basis_none)) }
            from.forEach { key ->
                row(key.toString()) { first ->
                    if (isWeek) {
                        val there = key in ui.data.dayKeys()
                        ListRow(
                            null, ui.dayText(key), if (there) daySub(ui, key) else stringResource(R.string.proactive_know_gone), first = first,
                            onClick = if (there) ({ ui.open(KnowPage.Day(key)) }) else null,
                        ) { if (there) RowChevron() }
                    } else {
                        val there = ui.data.span(SpanKind.Week, key) != null
                        ListRow(
                            null, ui.spanName(SpanKind.Week, key),
                            if (there) spanSub(ui, SpanKind.Week, key) else stringResource(R.string.proactive_know_gone), first = first,
                            onClick = if (there) ({ ui.open(KnowPage.Span(SpanKind.Week, key)) }) else null,
                        ) { if (there) RowChevron() }
                    }
                }
            }
        }
    }
}

/**
 * Which notifications a segment-digest sentence was written from. The sentence records only the app, the conversation name and the start and end times, so it lists that conversation (the app if no conversation name was recorded)
 * stored notifications in that period, possibly a few more segments than it was based on. Raw text is kept only two days: when it is gone, say clearly whether it expired, was deleted because the switch is off, or cannot be read.
 */
@Composable
private fun NotePage(ui: KnowUi, page: KnowPage.Note) {
    val n = ui.data.notes.firstOrNull { it.id == page.id } ?: return
    val raw by produceState<RawNotices?>(null, n) { value = ui.runtime.learnRaw(n) }
    LazyPage(stringResource(R.string.proactive_know_raw), ui.up, ui.listState(page)) {
        label("note") { stringResource(R.string.proactive_know_basis_line) }
        card("note") {
            row { first -> ListRow(null, n.text, ui.noteSub(n), first = first) }
            row { first ->
                ListRow(null, stringResource(R.string.proactive_know_delete_note), first = first, onClick = { ui.runtime.onLearn { deleteNote(n.id) } })
            }
        }
        label("raw") { stringResource(if (n.title != null) R.string.proactive_know_raw_label else R.string.proactive_know_raw_label_app) }
        card("raw") {
            when (val r = raw) {
                null -> Unit
                RawNotices.Off -> note { EmptyNote(stringResource(R.string.proactive_know_raw_off)) }
                RawNotices.Unavailable -> note { EmptyNote(stringResource(R.string.proactive_know_raw_unavailable)) }
                is RawNotices.Found -> {
                    if (r.entries.isEmpty()) note {
                        val expired = n.toMs < System.currentTimeMillis() - NoticeJournal.KEEP_MS
                        EmptyNote(stringResource(if (expired) R.string.proactive_know_raw_expired else R.string.proactive_know_raw_none))
                    }
                    r.entries.forEach { e ->
                        row { first ->
                            // A sentence with no conversation name: these segments may come from several conversations, so write out each one's conversation name
                            val chat = e.title.takeIf { n.title == null && it.isNotBlank() }
                            ListRow(null, e.text, listOfNotNull(chat, e.sender, ui.timeFormat.format(java.util.Date(e.atMs))).joinToString(" · "), first = first)
                        }
                    }
                }
            }
        }
    }
}

// ---- Topics, contacts, clearing ----

@Composable
private fun TopicsPage(ui: KnowUi, topics: List<ObservedTopic>, level: LearnLevel, storeUnavailable: Boolean, onMerge: (ObservedTopic) -> Unit) {
    // With only one topic there is nothing to merge into, so no "Merge into"
    val merge: ((ObservedTopic) -> Unit)? = if (topics.size > 1) onMerge else null
    // How many days count as established follows aggressiveness. Re-sort only when the topics change, not on every recomposition
    val (sure, unsure) = remember(topics, level) {
        val now = System.currentTimeMillis()
        topics.sortedByDescending { it.score(now) }.partition { level.established(it) }
    }
    LazyPage(stringResource(R.string.proactive_know_topics), ui.up, ui.listState(KnowPage.Topics)) {
        card("sure") {
            if (sure.isEmpty()) note {
                EmptyNote(stringResource(if (storeUnavailable) R.string.proactive_learn_state_store else R.string.proactive_learn_empty))
            }
            sure.forEach { t -> row(t.id) { first -> TopicRow(t, first, ui.label, ui.dateFormat, merge?.let { { it(t) } }) { ui.runtime.onLearn { deleteTopic(t.id) } } } }
        }
        if (unsure.isNotEmpty()) {
            label("unsure") { stringResource(R.string.proactive_learn_unsure) }
            card("unsure") {
                unsure.forEach { t -> row(t.id) { first -> TopicRow(t, first, ui.label, ui.dateFormat, merge?.let { { it(t) } }) { ui.runtime.onLearn { deleteTopic(t.id) } } } }
            }
        }
    }
}

@Composable
private fun ContactsPage(ui: KnowUi, contacts: List<ObservedContact>, topics: List<ObservedTopic>, onRelation: (ObservedContact) -> Unit) {
    val (sure, unsure) = remember(contacts) {
        val now = System.currentTimeMillis()
        contacts.sortedByDescending { it.score(now) }.partition { it.established }
    }
    val topicLabels = remember(topics) { topics.associate { it.id to it.label } }
    LazyPage(stringResource(R.string.proactive_learn_contacts), ui.up, ui.listState(KnowPage.Contacts)) {
        card("sure") {
            if (sure.isEmpty()) note { EmptyNote(stringResource(R.string.proactive_learn_contacts_empty)) }
            sure.forEach { c ->
                row(c.id) { first -> ContactRow(c, first, ui.label, topicLabels, ui.dateFormat, { onRelation(c) }) { ui.runtime.onLearn { deleteContact(c.id) } } }
            }
        }
        if (unsure.isNotEmpty()) {
            label("unsure") { stringResource(R.string.proactive_learn_unsure) }
            card("unsure") {
                unsure.forEach { c ->
                    row(c.id) { first -> ContactRow(c, first, ui.label, topicLabels, ui.dateFormat, { onRelation(c) }) { ui.runtime.onLearn { deleteContact(c.id) } } }
                }
            }
        }
        item(key = "footer") { FooterNote(stringResource(R.string.proactive_learn_contacts_sub)) }
    }
}

@Composable
private fun ClearPage(
    ui: KnowUi, clearable: List<String>, topicsBlocked: Int, contactsBlocked: Int, onClearAll: () -> Unit, onClearApp: (String) -> Unit,
) {
    PageScaffold(stringResource(R.string.proactive_know_clear), ui.up) {
        GroupCard {
            // "Clear all" is always there: nothing listed on the page does not mean nothing is stored -- when a store cannot be read, clearing is the only way to delete it (see StoreCodec)
            ListRow(null, stringResource(R.string.proactive_learn_clear_all), first = true, onClick = onClearAll)
            // Clear what came from one app: lists apps that have topic evidence, contacts, or sentences in digests of any level
            clearable.forEach { pkg ->
                ListRow(null, stringResource(R.string.proactive_learn_clear_app, ui.label(pkg)), onClick = { onClearApp(pkg) })
            }
        }
        if (topicsBlocked > 0 || contactsBlocked > 0) GroupCard {
            if (topicsBlocked > 0) {
                ListRow(
                    null, stringResource(R.string.proactive_learn_topics_allow_again), stringResource(R.string.proactive_learn_topics_blocked, topicsBlocked),
                    first = true, onClick = { ui.runtime.onLearn { allowDeletedTopics() } },
                )
            }
            if (contactsBlocked > 0) {
                ListRow(
                    null, stringResource(R.string.proactive_learn_contacts_allow_again), stringResource(R.string.proactive_learn_contacts_blocked, contactsBlocked),
                    first = topicsBlocked == 0, onClick = { ui.runtime.onLearn { allowDeletedContacts() } },
                )
            }
        }
    }
}

/** One topic: name (plain text), kind, which apps confirmed it over how many days, last seen, times opened or swiped away; delete on the right. */
@Composable
private fun TopicRow(
    t: ObservedTopic, first: Boolean, label: (String) -> String, dateFormat: java.text.DateFormat, onMerge: (() -> Unit)?, onDelete: () -> Unit,
) {
    val apps = t.evidence.keys.joinToString(", ", transform = label)
    // The topic name is shown as plain text; sensitive ones get a small plain-text marker after it
    ListRow(
        null, if (t.sensitive) t.label + " · " + stringResource(R.string.proactive_learn_sensitive_tag) else t.label,
        stringResource(R.string.proactive_learn_topic_detail, stringResource(kindLabel(t.kind)), apps, t.days, dateFormat.format(java.util.Date(t.lastSeenMs))),
        first = first,
        detail = stringResource(R.string.proactive_learn_topic_outcomes, t.apps, t.opened, t.dismissed),
    ) {
        Row {
            if (onMerge != null) TextButton(onMerge) { Text(stringResource(R.string.proactive_learn_topic_merge)) }
            TextButton(onDelete) { Text(stringResource(R.string.proactive_learn_delete)) }
        }
    }
}

/**
 * One contact: name (plain text), type, which app, relation (guessed ones marked "Guess", user-set ones marked "Set by you"), days seen, last seen;
 * the next line is the linked topics. Change relation and delete on the right.
 */
@Composable
private fun ContactRow(
    c: ObservedContact,
    first: Boolean,
    label: (String) -> String,
    topicLabels: Map<String, String>,
    dateFormat: java.text.DateFormat,
    onRelation: () -> Unit,
    onDelete: () -> Unit,
) {
    val rel = stringResource(relationLabel(c.relation))
    val relation = when {
        c.userSet -> stringResource(R.string.proactive_learn_rel_user, rel)
        c.relation == ContactRelation.Unknown -> rel
        else -> stringResource(R.string.proactive_learn_rel_guess, rel)
    }
    val type = stringResource(if (c.type == ContactType.Group) R.string.proactive_learn_type_group else R.string.proactive_learn_type_person)
    val linked = c.topics.mapNotNull(topicLabels::get)
    ListRow(
        null, c.name,
        stringResource(R.string.proactive_learn_contact_detail, type, label(c.packageName), relation, c.days.size, dateFormat.format(java.util.Date(c.lastSeenMs))),
        first = first,
        detail = if (linked.isEmpty()) null else stringResource(R.string.proactive_learn_contact_topics, linked.joinToString(", ")),
    ) {
        Row {
            TextButton(onRelation) { Text(stringResource(R.string.proactive_learn_relation)) }
            TextButton(onDelete) { Text(stringResource(R.string.proactive_learn_delete)) }
        }
    }
}

private fun relationLabel(r: ContactRelation): Int = when (r) {
    ContactRelation.Family -> R.string.proactive_learn_rel_family
    ContactRelation.Partner -> R.string.proactive_learn_rel_partner
    ContactRelation.Friend -> R.string.proactive_learn_rel_friend
    ContactRelation.Colleague -> R.string.proactive_learn_rel_colleague
    ContactRelation.Classmate -> R.string.proactive_learn_rel_classmate
    ContactRelation.Other -> R.string.proactive_learn_rel_other
    ContactRelation.Unknown -> R.string.proactive_learn_rel_unknown
}

private fun kindLabel(k: TopicKind): Int = when (k) {
    TopicKind.Interest -> R.string.proactive_learn_kind_interest
    TopicKind.Follow -> R.string.proactive_learn_kind_follow
    TopicKind.Shopping -> R.string.proactive_learn_kind_shopping
    TopicKind.Service -> R.string.proactive_learn_kind_service
    TopicKind.Routine -> R.string.proactive_learn_kind_routine
}

/**
 * Which apps "Clear what came from it" lists: those with topic evidence, those with contacts, those with sentences in segment digests or daily (weekly, monthly) digests that relied on them,
 * and those whose digest summary was written from their sentences (counted only while the summary still exists; after segment digests expire, it may remain only in the summary),
 * or those whose raw notification text is still kept ([raw]) -- an app that just had a few notifications and nothing digested yet has only raw text, and without listing it the only option would be to clear everything.
 */
internal fun clearableApps(
    topics: List<com.ganguydhrubo.aira.core.proactive.ObservedTopic>,
    contacts: List<com.ganguydhrubo.aira.core.proactive.ObservedContact>,
    notes: List<com.ganguydhrubo.aira.core.proactive.DigestNote>,
    days: List<com.ganguydhrubo.aira.core.proactive.DayDigest>,
    spans: List<com.ganguydhrubo.aira.core.proactive.SpanDigest>,
    raw: Set<String> = emptySet(),
): Set<String> = LinkedHashSet<String>().apply {
    topics.forEach { addAll(it.evidence.keys) }
    contacts.forEach { add(it.packageName) }
    notes.forEach { add(it.packageName) }
    // After a summary is cleared the source record may remain: count it only while the summary still has text, otherwise the listed app actually has nothing left to clear
    days.forEach { d ->
        d.lines.forEach { addAll(it.apps) }
        if (d.brief.isNotEmpty()) addAll(d.briefApps)
    }
    spans.forEach { s ->
        s.lines.forEach { addAll(it.apps) }
        if (s.brief.isNotEmpty()) addAll(s.briefApps)
    }
    addAll(raw)
}

/**
 * The one-line note at the top of the daily digest card on a day's page; null when none is needed (it has sentences). What the page says must be true:
 * the lines saying "it will be digested automatically" and "tap the row below" are used only when it can really be done now ([canMake]: master switch and "Daily message digest" both on, model confirmed).
 */
internal fun dayNote(digest: DayDigest?, removed: Boolean, isToday: Boolean, canMake: Boolean): Int? = when {
    digest != null -> if (digest.lines.isEmpty()) R.string.proactive_learn_day_nothing else null
    // Deleted ones: no longer made automatically. Today's can be made again by tapping the row below when it can be made
    removed -> if (isToday && canMake) R.string.proactive_learn_span_removed else R.string.proactive_know_removed
    !canMake -> R.string.proactive_learn_empty
    isToday -> R.string.proactive_learn_day_none
    else -> R.string.proactive_know_day_pending
}

/** The one-line note at the top of the card on the page of a week (month); [canMake] is "this is this week (month), and it can be made now". */
internal fun spanNote(digest: SpanDigest?, removed: Boolean, kind: SpanKind, canMake: Boolean): Int? = when {
    digest != null -> if (digest.lines.isEmpty()) R.string.proactive_learn_span_nothing else null
    removed -> if (canMake) R.string.proactive_learn_span_removed else R.string.proactive_know_removed
    !canMake -> R.string.proactive_learn_empty
    kind == SpanKind.Week -> R.string.proactive_learn_week_none
    else -> R.string.proactive_learn_month_none
}

/**
 * Why manual "Digest so far" cannot be done right now (the line to show); null when it can be done.
 * Budget used up -- worked out from the ledger ([budgetOut]), or the request was refused and the executor remembers not to send again today ([LearnStatus.BudgetUsedUp]);
 * the "App access" setting cannot be read and everything is paused. At those times tapping the button would send no request, and the page must say so instead of doing nothing.
 */
internal fun makeBlocked(budgetOut: Boolean, status: LearnStatus): Int? = when {
    status == LearnStatus.Suspended -> R.string.proactive_status_access
    budgetOut || status == LearnStatus.BudgetUsedUp -> R.string.proactive_learn_state_budget
    else -> null
}
