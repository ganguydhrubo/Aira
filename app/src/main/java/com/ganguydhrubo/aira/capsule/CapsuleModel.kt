package com.ganguydhrubo.aira.capsule

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.web.KeptPage
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.trPlural
import com.ganguydhrubo.aira.task.ConfirmationCopy
import com.ganguydhrubo.aira.settings.ui.StatusCopy
import com.ganguydhrubo.aira.core.agent.RunProgress
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.chat.ui.Exchange
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The three-way floating capsule choice in Settings; stored by name, and when it is not recognised (never set, older version) the default is "always show" (the screen can be double-tapped to send at any time). */
enum class CapsuleMode {
    Off, DuringTasks, Always;

    companion object {
        val DEFAULT = Always
        fun parse(name: String?): CapsuleMode = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** Opacity of a resting dot; the slider stops only at these four levels, and Settings stores a percentage. */
enum class CapsuleIdleOpacity(val percent: Int) {
    P20(20), P40(40), P70(70), P100(100);

    val alpha: Float get() = percent / 100f

    companion object {
        val DEFAULT = P40
        fun snap(percent: Int): CapsuleIdleOpacity = entries.minBy { kotlin.math.abs(it.percent - percent) }
        fun parse(percent: Int): CapsuleIdleOpacity = entries.firstOrNull { it.percent == percent } ?: DEFAULT
    }
}

/** Levels of overall scaling of the expanded capsule card; the slider stops only at these four levels, and Settings stores a percentage (85 = 0.85x). Only the expanded card is scaled;
 * the collapsed dot, the capsule bar and the press-to-talk panel do not change with it. */
enum class CapsuleCardScale(val percent: Int) {
    Small(85), Normal(100), Large(115), XLarge(130);

    val factor: Float get() = percent / 100f

    /**
     * The width the card uses before scaling (standard dp): the card content is rendered enlarged by [factor], so the upper limit is divided back by [factor],
     * and at any level the rendered width never exceeds "screen width minus 24dp" and is not below 240dp, the same bounds as the standard level.
     */
    fun width(screenWidthDp: Int): Dp = minOf(CardWidth, ((screenWidthDp - 24) / factor).coerceAtLeast(240f / factor).dp)

    companion object {
        val DEFAULT = Normal
        fun parse(percent: Int): CapsuleCardScale = entries.firstOrNull { it.percent == percent } ?: DEFAULT
    }
}

/** Card width at the standard level; for the enlarged and reduced levels see [CapsuleCardScale.width]. */
val CardWidth = 322.dp

/**
 * How one task looks right now: id ([TaskRun.key]), its conversation, state, and how far the takeover has got;
 * the card also needs its goal [goal] and how this exchange looks now [exchange] (steps, what you need to do, result, derived the same way as on the conversation page).
 * [queueAhead]/[queueBehind] are how many items are before and after it in the takeover queue (the main screen hands over one app at a time); when it is not in the queue or unknown [queueAhead] is -1,
 * and then it is ordered by when it started waiting for takeover. [runId] is its run record (the turn noted in the conversation carries the same id; null before a record has been opened).
 * [onScreen] means it is operating a screen right now: it has its own virtual screen ([com.ganguydhrubo.aira.task.TaskRun.displayId] is not -1),
 * or is using the built-in browser ([com.ganguydhrubo.aira.task.TaskRun.webOpen]); the card uses this to choose a task card or a chat card.
 * [steers] are the messages it was steered with while in progress and where they went ([com.ganguydhrubo.aira.task.TaskRun.steers]), placed after the original message in the card exchange.
 */
data class CapsuleRun(
    val key: String,
    val conversationId: String,
    val state: TaskState,
    val stage: Takeover.Stage = Takeover.Stage.None,
    val goal: String = "",
    val exchange: Exchange? = null,
    val queueAhead: Int = -1,
    val queueBehind: Int = 0,
    val runId: String? = null,
    val onScreen: Boolean = false,
    val steers: List<SteerNote> = emptyList(),
)

/**
 * All the inputs that decide what the capsule shows: the tasks ([runs], including just-finished ones already in a final state), the switch, whether the Aira UI is in the foreground,
 * whether the screen is on and unlocked, whether the accessibility service is running and the overlay can be drawn, whether the card is expanded ([cardOpen]), and the page left running in the background after a task ended ([kept]).
 */
data class CapsuleInputs(
    val runs: List<CapsuleRun>,
    val mode: CapsuleMode,
    val airaInForeground: Boolean,
    val screenInteractive: Boolean,
    val serviceAvailable: Boolean,
    val cardOpen: Boolean = false,
    val kept: KeptPage? = null,
    val fullscreen: Boolean = false,
    /** Count of proactive-capability items judged worth a reminder that the user has not yet seen in the reminder list (only the number, no text from the notification). */
    val notices: Int = 0,
)

/** Capsule states, ordered from highest to lowest priority (smaller [ordinal] shows first); [Idle] is the icon with no task when "always show". */
enum class CapsuleKind {
    HandedOver, NeedTakeover, NeedConfirm, NeedAnswer,
    /** Needs you to do something on the phone (such as choosing one in a system picker); it continues by itself once done. */
    NeedStep,
    Held, Running, Done, Failed, Cancelled,
    /** No task running; the page left running in the background after a task ended ("Background page running", green dot). */
    KeptPage,
    /** When nothing else is going on, a notification judged worth a reminder has not been seen: a number on the idle icon corner, and tapping it opens the reminder list. Does not expand, no text. */
    Notice,
    Idle;

    /** Needs you (the capsule turns orange). When the app has been handed to you ([HandedOver]) it is the bar at the top and is not counted here. */
    val needsYou: Boolean get() = this == NeedTakeover || this == NeedConfirm || this == NeedAnswer || this == NeedStep

    /** Not yet finished (running, waiting for you, waiting for a condition); [KeptPage], [Notice], [Idle] do not count. */
    val active: Boolean get() = this != Done && this != Failed && this != Cancelled && this != KeptPage && this != Notice && this != Idle
}

sealed interface CapsuleView {
    data object Hidden : CapsuleView

    /**
     * Show the capsule (or the "You are handling it" bar): [text] is that line of text (with "N in total" already joined on), [detail] exists only for [CapsuleKind.HandedOver],
     * and is the small text under that bar. [count] is the number of tasks in progress (for [CapsuleKind.Notice] the number of unseen reminders), [needCount] is how many of them need you.
     * [runKey]/[conversationId] are the item the capsule is talking about. Normally it is a single Aira icon (state drawn on the ring and badge),
     * with [pill] it expands into a capsule with that line of text (when something needs you or just finished). While [widthEpoch] is unchanged the capsule only widens and never narrows,
     * and when it changes (state changed or a different item) the width is set again.
     */
    data class Shown(
        val kind: CapsuleKind,
        val text: String,
        val detail: String? = null,
        val count: Int = 0,
        val needCount: Int = 0,
        val runKey: String? = null,
        val conversationId: String? = null,
        val pill: Boolean = false,
        val widthEpoch: Int = 0,
    ) : CapsuleView
}

/**
 * Pure logic of the capsule: call [update] each time an input changes (or [nextChangeAt] arrives) to get what to show now. Rules:
 * - Not shown: the switch is off, the accessibility service is unavailable, the Aira UI is in the foreground, or the screen is off or locked;
 * - Show only the most urgent item at a time, priority in [CapsuleKind]; with several items "N in total" is added, and if some need you it turns orange: "1 needs you · 2 in total";
 * - Normally a single icon: while running or waiting for a condition only the ring and badge change, and a new step does not expand it;
 * - When something needs you and the user has not yet seen it in the card it expands into a capsule and stays until the card is opened or that item no longer needs you;
 *   the items seen when the card is opened (same item, same wait) count as seen; after collapsing it goes back to a dot (orange), and expands again only when a new one comes;
 * - Done / failed / stopped first expands for [PILL_MS], then shrinks back to a dot with a result badge, and disappears after [LINGER_MS] in total (with "always show" it returns to the icon);
 *   one seen in the card is a dot straight away; while the card is expanded this time is paused: a result the user is looking at is not taken away, and after the card collapses the remaining time continues;
 *   one that disappeared after its time does not come back (even if the caller still lists it later); when a conversation is deleted ([forget]) its finished tasks disappear at once;
 * - With no task and the results finished, while the page left running in the background after a task ended is still running, it expands into "Background page running" and stays (when the switch is "never show" it is still not shown,
 *   relying only on notifications);
 * - When nothing else is going on and the switch is "always show", a notification judged worth a reminder and not yet seen writes a number on the icon corner ([CapsuleKind.Notice]), without expanding or timing;
 * - When the sentence changes within the same item and state, each sentence stays at least [MIN_SENTENCE_MS] and only the last one arriving in that time is kept; a change of state or item switches at once.
 * In what order the card picks that one item, see [cardRuns].
 * [reasonLabel] turns the takeover reason (login etc.) into a human-readable name, null when not recognised. Time is supplied by the caller; tests use a fake clock.
 */
class CapsuleModel(private val reasonLabel: (String) -> String? = { null }) {
    private class Ended(val run: CapsuleRun, val at: Long)

    /** The moment one item is waiting right now: the same item, the same state and the same takeover stage count as the same one. */
    private data class Mark(val key: String, val state: TaskState, val stage: Takeover.Stage)

    /** When each task first appeared: when equally urgent they are ordered by it, and the card shows elapsed time. */
    private val firstSeen = HashMap<String, Long>()
    private val ended = HashMap<String, Ended>()
    /** Finished tasks removed after their time ran out or the conversation was deleted: when the caller still lists them they are no longer recorded in [ended]; those the caller no longer lists are forgotten. */
    private val dropped = HashSet<String>()
    /** Tasks waiting for takeover or already taken over, by when they started waiting: the main screen hands over one at a time, and the one in front is handled first. */
    private val takeoverSince = LinkedHashMap<String, Long>()
    /** Needs-you items and results the user has seen in the card: they no longer expand into a capsule. */
    private val seen = HashSet<Mark>()
    /** The moment the card expanded; tasks that finish while it is expanded do not count time. */
    private var frozenSince: Long? = null
    private var lastRuns: List<CapsuleRun> = emptyList()

    private var shownIdentity: Triple<CapsuleKind, String?, Boolean>? = null
    private var shownText: String? = null
    private var shownAt = 0L
    private var epoch = 0

    /** With unchanged input, the next moment the output will change (a sentence waiting to be swapped, shrinking back to a dot after done, and disappearing); null if none. */
    var nextChangeAt: Long? = null
        private set

    fun update(inputs: CapsuleInputs, now: Long): CapsuleView {
        nextChangeAt = null
        lastRuns = inputs.runs
        val keys = inputs.runs.map { it.key }.toSet()
        inputs.runs.forEach { firstSeen.getOrPut(it.key) { now } }
        if (inputs.cardOpen) {
            if (frozenSince == null) frozenSince = now
        } else frozenSince?.let { since ->
            // Card collapsed: the expanded stretch does not count, and finished tasks continue with their remaining time
            val paused = now - since
            ended.replaceAll { _, e -> Ended(e.run, e.at + paused) }
            frozenSince = null
        }
        dropped.retainAll(keys)
        inputs.runs.filter { it.state.ended() && it.key !in dropped }.forEach { ended.getOrPut(it.key) { Ended(it, frozenSince ?: now) } }
        if (frozenSince == null) drop(ended.filterValues { now - it.at >= LINGER_MS }.keys)
        firstSeen.keys.retainAll(keys + ended.keys)
        val waiting = inputs.runs.filter { it.state is TaskState.WaitingTakeover && it.stage != Takeover.Stage.None }.map { it.key }
        takeoverSince.keys.retainAll(waiting.toSet())
        waiting.forEach { takeoverSince.getOrPut(it) { now } }
        // Of those seen keep only the ones still present; while the card is expanded, the needs-you items and results at this moment all count as seen
        val marks = needMarks(inputs.runs) + ended.values.map { it.run.mark() }
        seen.retainAll(marks)
        if (inputs.cardOpen) seen += marks

        if (inputs.mode == CapsuleMode.Off || !inputs.serviceAvailable || inputs.fullscreen || inputs.airaInForeground || !inputs.screenInteractive) {
            // When it appears again show the latest sentence directly, without continuing the previous throttling
            shownIdentity = null
            shownText = null
            return CapsuleView.Hidden
        }
        val candidate = activeView(inputs.runs) ?: endedView(now) ?: keptView(inputs.kept) ?: noticeView(inputs) ?: idleView(inputs.mode) ?: run {
            shownIdentity = null
            shownText = null
            return CapsuleView.Hidden
        }
        return throttle(candidate, now)
    }

    /** Conversation [conversationId] was deleted: its finished tasks are removed from the capsule and card at once, those in progress stay as they are. */
    fun forget(conversationId: String) = drop(ended.filterValues { it.run.conversationId == conversationId }.keys)

    private fun drop(keys: Set<String>) {
        ended.keys.removeAll(keys)
        dropped += keys
    }

    private fun needMarks(runs: List<CapsuleRun>): Set<Mark> =
        runs.filter { it.state != TaskState.Idle && !it.state.ended() && describe(it).kind.needsYou }.map { it.mark() }.toSet()

    private fun CapsuleRun.mark() = Mark(key, state, stage)

    private fun activeView(runs: List<CapsuleRun>): CapsuleView.Shown? {
        val active = runs.filter { it.state != TaskState.Idle && !it.state.ended() }
        if (active.isEmpty()) return null
        val described = active.map { it to describe(it) }
        // Among equally urgent ones, first the one ahead in the takeover queue, then the one that started first
        val (top, line) = described.minWith(order)
        val count = active.size
        val needCount = described.count { it.second.kind.needsYou }
        var detail: String? = null
        val text = when {
            line.kind == CapsuleKind.HandedOver -> {
                val behind = spot(top)?.second ?: described.count { it.first !== top && it.second.kind == CapsuleKind.NeedTakeover }
                detail = if (behind > 0) trPlural(R.plurals.capsule_behind, behind)
                    else listOfNotNull(line.reason, tr(R.string.capsule_then_tap_right)).joinToString(" · ")
                line.text
            }
            count >= 2 && needCount > 0 -> tr(R.string.capsule_need_of_total, needCount, count)
            count >= 2 -> tr(R.string.capsule_of_total, line.text, count)
            else -> line.text
        }
        // Something needs you that has not been seen in the card: expand into a capsule and stay
        val pill = line.kind.needsYou && described.any { (r, l) -> l.kind.needsYou && r.mark() !in seen }
        return CapsuleView.Shown(line.kind, text, detail, count, needCount, top.key, top.conversationId, pill = pill)
    }

    /** The most recently finished one: first expands into a capsule, then shrinks back to a dot with a result badge; one seen in the card is a dot straight away; paused while the card is expanded. */
    private fun endedView(now: Long): CapsuleView.Shown? {
        val last = ended.values.maxByOrNull { it.at } ?: return null
        val age = (frozenSince ?: now) - last.at
        val pill = age < PILL_MS && last.run.mark() !in seen
        if (frozenSince == null) later(last.at + if (pill) PILL_MS else LINGER_MS)
        val (kind, text) = endedLine(last.run.state)
        return CapsuleView.Shown(kind, text, runKey = last.run.key, conversationId = last.run.conversationId, pill = pill)
    }

    private fun endedLine(s: TaskState): Pair<CapsuleKind, String> = when (s) {
        is TaskState.Succeeded -> CapsuleKind.Done to tr(R.string.capsule_done_tap)
        is TaskState.Failed -> CapsuleKind.Failed to tr(R.string.capsule_failed_tap)
        else -> CapsuleKind.Cancelled to tr(R.string.capsule_stopped)
    }

    /**
     * The items the card picks one from (the input of the last [update], see [CapsuleCards.of]): in-progress ones by urgency (equally urgent, earlier started first),
     * followed by finished ones not yet gone (most recently finished first). While running or waiting for a condition they carry the start time; those waiting for takeover carry the counts before and after them.
     */
    fun cardRuns(): List<CardRun> {
        val active = lastRuns.filter { it.state != TaskState.Idle && !it.state.ended() }
            .map { it to describe(it) }
            .sortedWith(order)
        val activeKeys = active.map { it.first.key }.toSet()
        return active.map { (r, line) ->
            val (ahead, behind) = spot(r) ?: (0 to 0)
            val timed = line.kind == CapsuleKind.Running || line.kind == CapsuleKind.Held
            CardRun(r, line.kind, line.text, startedAt = if (timed) firstSeen[r.key] else null, ahead = ahead, behind = behind)
        } + ended.values.filter { it.run.key !in activeKeys }.sortedByDescending { it.at }.map { e ->
            val (kind, text) = endedLine(e.run.state)
            CardRun(e.run, kind, text)
        }
    }

    /**
     * How a single item looks in the card (without [update], no ordering): used elsewhere when following just one item (the conversation panel of the page on the browser page).
     * A finished one uses the finished wording; one waiting for takeover uses its own queue position.
     */
    fun cardRunOf(r: CapsuleRun): CardRun {
        if (r.state.ended()) {
            val (kind, text) = endedLine(r.state)
            return CardRun(r, kind, text)
        }
        val line = describe(r)
        return CardRun(r, line.kind, line.text, ahead = r.queueAhead.coerceAtLeast(0), behind = r.queueBehind)
    }

    /** Most urgent first; among equally urgent, the one ahead in the takeover queue first, then by start time. */
    private val order = compareBy<Pair<CapsuleRun, Line>>(
        { it.second.kind.ordinal }, { spot(it.first)?.first ?: Int.MAX_VALUE }, { firstSeen[it.first.key] ?: 0L },
    )

    /** How many items are before and after it in the takeover queue: use the real queue position if there is one, otherwise order by when it started waiting for takeover; null if not waiting for takeover. */
    private fun spot(r: CapsuleRun): Pair<Int, Int>? {
        if (r.queueAhead >= 0) return r.queueAhead to r.queueBehind
        val queue = takeoverSince.keys.toList()
        val i = queue.indexOf(r.key)
        return if (i < 0) null else i to queue.size - 1 - i
    }

    /** The page left running in the background: expands into a capsule and talks about the conversation it came from. */
    private fun keptView(kept: KeptPage?): CapsuleView.Shown? =
        kept?.let { CapsuleView.Shown(CapsuleKind.KeptPage, KEPT, conversationId = it.conversationId, pill = true) }

    /**
     * Count of reminders worth showing: like the idle icon it exists only with "always show" ("show when there are tasks" covers only tasks; then the reminder list is reached from the proactive-capability page).
     * It is only a number on an icon corner, without expanding or text: text in notifications (anyone can send it) does not go on the capsule.
     */
    private fun noticeView(inputs: CapsuleInputs): CapsuleView.Shown? =
        if (inputs.mode == CapsuleMode.Always && inputs.notices > 0) CapsuleView.Shown(CapsuleKind.Notice, "", count = inputs.notices) else null

    private fun idleView(mode: CapsuleMode): CapsuleView.Shown? =
        if (mode == CapsuleMode.Always) CapsuleView.Shown(CapsuleKind.Idle, "") else null

    /**
     * When the sentence changes within the same item and state: if less than [MIN_SENTENCE_MS] since the previous sentence, hold the previous one and swap to the latest then.
     * Expanding and shrinking back also count as a new stretch, and the capsule sets its width again.
     */
    private fun throttle(v: CapsuleView.Shown, now: Long): CapsuleView.Shown {
        val identity = Triple(v.kind, v.runKey, v.pill)
        if (identity != shownIdentity) {
            shownIdentity = identity
            shownText = v.text
            shownAt = now
            epoch++
            return v.copy(widthEpoch = epoch)
        }
        if (v.text != shownText) {
            if (now - shownAt >= MIN_SENTENCE_MS) {
                shownText = v.text
                shownAt = now
            } else {
                later(shownAt + MIN_SENTENCE_MS)
            }
        }
        return v.copy(text = shownText ?: v.text, widthEpoch = epoch)
    }

    private fun later(at: Long) {
        nextChangeAt = nextChangeAt?.coerceAtMost(at) ?: at
    }

    private class Line(val kind: CapsuleKind, val text: String, val reason: String? = null)

    private fun describe(r: CapsuleRun): Line = when (val s = r.state) {
        is TaskState.WaitingTakeover -> when (r.stage) {
            Takeover.Stage.HandedOver -> Line(CapsuleKind.HandedOver, HANDED_OVER, reasonLabel(s.reason))
            Takeover.Stage.Waiting -> Line(
                CapsuleKind.NeedTakeover,
                tr(R.string.capsule_needs_you, reasonLabel(s.reason) ?: oneLine(s.message).ifEmpty { tr(R.string.capsule_handle_it) }),
            )
            // The short stretch after it was handed back and before the loop moves on
            Takeover.Stage.None -> Line(CapsuleKind.Running, CONTINUING)
        }
        is TaskState.WaitingConfirmation -> Line(CapsuleKind.NeedConfirm, tr(R.string.capsule_needs_ok, ConfirmationCopy.actionLabel(s.request.action)))
        is TaskState.WaitingInput -> Line(CapsuleKind.NeedAnswer, tr(R.string.capsule_asks, oneLine(s.prompt)))
        is TaskState.Held -> if (s.reason.needsYou) Line(CapsuleKind.NeedStep, tr(R.string.capsule_needs_you, oneLine(s.reason.why).ifEmpty { tr(R.string.capsule_handle_it) }))
        else Line(CapsuleKind.Held, oneLine(s.reason.why).let { if (it.isEmpty()) tr(R.string.capsule_hold) else tr(R.string.capsule_hold_why, it) })
        is TaskState.Running -> Line(CapsuleKind.Running, runningText(s))
        else -> Line(CapsuleKind.Running, THINKING)
    }

    companion object {
        const val MIN_SENTENCE_MS = 1_500L
        /** How long it stays expanded as a capsule after being done. */
        const val PILL_MS = 4_000L
        /** How long it stays in total after being done (the expanded stretch plus the stretch shrunk back to a dot with a badge). */
        const val LINGER_MS = 10_000L
        val HANDED_OVER: String get() = tr(R.string.capsule_you_handle)
        val THINKING: String get() = tr(R.string.capsule_thinking)
        val PREPARING: String get() = tr(R.string.runtime_preparing)
        val CONTINUING: String get() = tr(R.string.capsule_continuing)
        val KEPT: String get() = tr(R.string.kept_capsule)

        /** What is being done now: when calling MCP it names the connector first; for replay and batch execution it writes progress; otherwise the words the model wrote with the call first, then the purpose in the call, and if neither a fixed wording. */
        fun runningText(s: TaskState.Running): String {
            s.mcpConnector?.let { return StatusCopy.callingMcp(it) }
            s.progress?.let { return progressText(it) }
            val said = listOfNotNull(s.narration, s.reason).map(::oneLine).firstOrNull { it.isNotEmpty() }
            return said ?: if (s.step == 0) PREPARING else THINKING
        }

        fun progressText(p: RunProgress): String = when (p) {
            is RunProgress.Replay -> tr(R.string.capsule_replay, p.step, p.total)
            is RunProgress.Batch -> trPlural(R.plurals.capsule_batch, p.steps)
            is RunProgress.Task -> StatusCopy.progress(p)
            is RunProgress.WaitingForApp -> tr(R.string.progress_waiting_app, p.app)
        }

        /** The text the model wrote, squeezed into one line. */
        private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()

        private fun TaskState.ended() = this is TaskState.Succeeded || this is TaskState.Failed || this == TaskState.Cancelled
    }
}

/**
 * Capsule transparency: a dot not touched for [IDLE_MS] fades to [BALL] (the ring and badge stay solid, managed by the UI);
 * on touch or a state change it recovers at once (the caller restarts timing from that moment). It does not fade when expanded as a capsule, when it needs you, or on the "Your turn" bar.
 */
object CapsuleFade {
    const val IDLE_MS = 3_000L
    const val BALL = 0.4f

    /** [idleFor] is how long since the last touch or state change. */
    fun alpha(kind: CapsuleKind, needCount: Int, pill: Boolean, idleFor: Long, idleAlpha: Float = BALL): Float = when {
        pill || kind.needsYou || needCount > 0 || kind == CapsuleKind.HandedOver -> 1f
        idleFor < IDLE_MS -> 1f
        else -> idleAlpha
    }
}
