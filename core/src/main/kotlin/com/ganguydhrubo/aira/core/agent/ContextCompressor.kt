package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.agent.StepSummary
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import com.ganguydhrubo.aira.core.tool.ToolIndex
import com.ganguydhrubo.aira.core.tool.Verb

/** [estimate]: a rough token estimate of [messages] (not calibrated), used to compare with the real usage after sending. [rewritten]: whether the request prefix was rewritten this time. */
data class Compressed(
    val messages: List<Message>,
    val foldedSteps: Int,
    val estimate: Int = TokenEstimate.of(messages),
    val rewritten: Boolean = false,
)

/**
 * The request is divided into cache zones: zone 0 system prompt and tools (unchanged within a task) -> zone 1 opening context (written only once) -> zone 2 history (append only) -> zone 3 tail
 * (this step's result, picture, runtime state). Providers cache by prefix, so messages already sent are normally sent again as they are.
 *
 * Compaction happens once only when the size of the whole request ([UsageMeter]: the latest real usage + the estimate since) crosses the trigger point ([ContextLimits.trigger]):
 * first the old results and old images before the latest [keepRecent] tool round trips are shortened
 * ([HistoryPruner.prune]); if still over, those round trips are folded into one deterministic "earlier steps" summary (no model call); the task's original words, interjections, reference material,
 * and the round trips of handing back and follow-ups are not folded. Compaction compresses to below [ContextLimits.target] (if it cannot get there, the smallest level that can),
 * and later requests = the result of this compaction + the messages appended after it, append only, until the trigger point is crossed again (after compaction at least one more [ContextLimits.margin] must grow).
 * Whole round trips are deleted, so the pairing of calls and results always stays complete.
 * It returns only copies, and the caller's full history is unchanged. One instance per task; the state is kept separately by context size.
 *
 * [structured]: the summary is written as "goal / confirmed facts / progress / next step" ([StepSummary]).
 * [diffScreens]: action results carry a diff screen (inlineScreen).
 */
class ContextCompressor(
    /** Look up the action a tool does by the called tool's name. */
    private val tools: ToolIndex,
    private val keepRecent: Int = 12,
    private val structured: Boolean = false,
    private val diffScreens: Boolean = false,
    private val triggerOverride: Int? = null,
    /** Triggered by round count: when live tool round trips exceed [keepRecent] + [foldEvery] the earliest are folded into the summary (null = not by round count, only by size, i.e. the status quo). */
    private val foldEvery: Int? = null,
) {
    /** The "real / rough" ratio: updated smoothly each time usage comes back ([TokenEstimate.calibrated]); it only decides when to compact and to what level, and does not change what was already sent. */
    private var observed: Double? = null
    /**
     * The ratio the estimate is multiplied by. Real usage is used only to raise this conservative floor, and does not lower the estimate of later increments:
     * low usage on an ordinary prompt does not mean the punctuation-dense JSON appended afterwards has the same chars/token ratio.
     */
    internal val scale: Double get() = observed?.coerceAtLeast(UNCALIBRATED_SCALE) ?: UNCALIBRATED_SCALE

    /** The last compaction: the start of the full history it covers [covered], what it was compressed into [base] (rough estimate [estimate]); [aggressive]: compressed at the level the model's too-long report calls for. */
    private class View(val covered: List<Message>, val base: List<Message>, val folded: Int, val aggressive: Boolean) {
        val estimate = TokenEstimate.of(base)
    }
    private val views = HashMap<Int, View>()

    /** After a request is sent: [estimated] is this request's rough estimate (including fixed overhead), [actual] is the input tokens the provider reported. */
    fun calibrate(estimated: Int, actual: Int) {
        observed = TokenEstimate.calibrated(observed, estimated, actual)
    }

    /** New task: compaction state is cleared (the calibration ratio is kept, same model). */
    fun forget() = views.clear()

    private fun tokens(ms: List<Message>) = TokenEstimate.of(ms) * scale

    /** The messages that will actually be sent after the last compaction (the full history if never compacted); the caller uses it to work out the current context size. */
    fun current(history: List<Message>, contextTokens: Int): List<Message> =
        sent(valid(views[contextTokens], history), history)

    /**
     * [currentTokens]: the size of the whole request (including fixed overhead, see [UsageMeter]); when null it is estimated in full from [current] plus [fixedOverhead]. Compaction happens only when the trigger point is crossed.
     * [aggressive]: the model has reported the context too long; ignoring the estimate, compress once keeping only the latest [AGGRESSIVE_KEEP] round trips (after that still append only).
     * [fixedOverhead]: the estimate (not multiplied by the ratio) of the part sent every time but not in [history] (base prompt, tool definitions);
     * used only when estimating the whole request and working out how much room messages may take; the trigger point itself does not deduct it.
     * [maxImages]: how many pictures a provider accepts in one request at most (pictures already sent are normally not replaced with placeholders, and only beyond this are the earliest replaced).
     */
    fun compress(
        history: List<Message>,
        contextTokens: Int,
        currentTokens: Int? = null,
        aggressive: Boolean = false,
        fixedOverhead: Int = 0,
        maxImages: Int = Int.MAX_VALUE,
    ): Compressed {
        val limits = ContextLimits.of(contextTokens, triggerOverride)
        val last = views[contextTokens]
        val view = valid(last, history)
        val sent = sent(view, history)
        val size = currentTokens ?: UsageMeter.of(sent, fixedOverhead, scale)
        // Hysteresis: after compaction at least one more margin must grow before compacting again, so history that cannot be compressed below the trigger point is not compacted every step; but it does not go past the usable window, and once past it every step must compact
        val trigger = view?.let {
            maxOf(limits.trigger, UsageMeter.estimate(it.estimate + fixedOverhead, scale) + limits.margin).coerceAtMost(limits.usable)
        } ?: limits.trigger
        val compact = (last != null && view == null) || (aggressive && view?.aggressive != true) || size > trigger
        // Round-count trigger: only to control history length. When the size is not over and the model has not reported too long, only the earliest round trips beyond the limit are folded into the summary (see [foldEvery]);
        // size/too-long go down the ladder below as before. After compaction the history goes back to keepRecent rounds and then only appends, until foldEvery more rounds have piled up before folding again (sawtooth, not compacting every step).
        val roundOver = foldEvery != null && toolRounds(sent) > keepRecent + foldEvery
        if (!compact && !roundOver) return Compressed(HistoryPruner.limitImages(sent, maxImages), view?.folded ?: 0)
        val next = if (compact) compact(history, limits, fixedOverhead, aggressive) else foldToRecent(history)
        views[contextTokens] = next
        return Compressed(HistoryPruner.limitImages(next.base, maxImages), next.folded, rewritten = true)
    }

    /**
     * The model reported the context too long: compress once more from the full history at the hard level (also recompress if the history grew again after the last hard compression).
     * Swap in what comes out only if it is smaller than what was just sent, and return true (the caller resends once on it); if the same size, it cannot be compressed further, and false is returned.
     */
    fun overflow(history: List<Message>, contextTokens: Int, fixedOverhead: Int = 0): Boolean {
        val current = sent(valid(views[contextTokens], history), history)
        val next = compact(history, ContextLimits.of(contextTokens, triggerOverride), fixedOverhead, aggressive = true)
        if (next.estimate >= TokenEstimate.of(current)) return false
        views[contextTokens] = next
        return true
    }

    /** The history covered by the compaction is used on only if it was not changed; otherwise (which does not happen in the normal flow) compress again. */
    private fun valid(v: View?, history: List<Message>) = v?.takeIf { it.covered.size <= history.size && history.subList(0, it.covered.size) == it.covered }

    /** Always a copy: the caller's history will still be appended to afterwards. */
    private fun sent(view: View?, history: List<Message>) =
        if (view == null) history.toList() else view.base + history.subList(view.covered.size, history.size)

    /**
     * One compaction, from light to heavy, taking the first one that gets the whole request below [ContextLimits.target] (the heaviest if none can):
     * only shorten old results before the latest [keepRecent] round trips -> then fold them into the summary -> keep only the latest round trip as it is and shorten the rest before folding,
     * the round trips kept as they are being [keepRecent], [AGGRESSIVE_KEEP], 1 in turn. When the model has reported too long, start from [AGGRESSIVE_KEEP].
     * When even at the heaviest level the whole request still exceeds [ContextLimits.usable] (the latest results are themselves too big), shorten big results starting from the newest until it fits.
     * What is compared is the estimate of messages: the target and usable window first deduct the fixed overhead (the same ratio), and the fixed overhead is counted only this once.
     */
    private fun compact(history: List<Message>, limits: ContextLimits, fixedOverhead: Int, aggressive: Boolean): View {
        val overhead = UsageMeter.estimate(fixedOverhead, scale)
        val target = limits.target - overhead
        val window = limits.usable - overhead
        val ladder = sequence {
            if (!aggressive) {
                val pruned = HistoryPruner.prune(history, tools, HistoryPruner.Cut(keepRecent))
                yield(Compressed(pruned, 0))
                yield(fold(pruned, keepRecent, false))
            }
            val last = HistoryPruner.prune(history, tools, HistoryPruner.LAST)
            for (keep in listOfNotNull(keepRecent.takeUnless { aggressive }, AGGRESSIVE_KEEP, 1).distinct()) yield(fold(last, keep, aggressive))
        }
        var chosen = Compressed(history, 0)
        for (c in ladder) {
            chosen = c
            if (tokens(c.messages) <= target) break
        }
        if (tokens(chosen.messages) > window) chosen = chosen.copy(messages = HistoryPruner.shrinkOversized(chosen.messages) { tokens(it) <= window })
        // A copy: when nothing was clipped, chosen may be the very history the caller will still append to
        return View(history.toList(), chosen.messages.toList(), chosen.foldedSteps, aggressive)
    }

    /** Only to control the round count: when the size is not over and the model did not report too long, fold the earliest round trips beyond the limit into the summary, leaving the latest [keepRecent] as they are (no whole-segment shortening by target, and no switch to a harder level). */
    private fun foldToRecent(history: List<Message>): View {
        val pruned = HistoryPruner.prune(history, tools, HistoryPruner.Cut(keepRecent))
        val folded = fold(pruned, keepRecent, aggressive = false)
        return View(history.toList(), folded.messages.toList(), folded.foldedSteps, aggressive = false)
    }

    /** The number of round trips in a stretch of messages where the model started tool calls (a folded summary has no tool calls and is not counted). */
    private fun toolRounds(ms: List<Message>) = ms.count { it.role == Role.Assistant && it.parts.any { p -> p is Part.ToolCall } }

    private fun fold(pruned: List<Message>, keep: Int, aggressive: Boolean): Compressed {
        // One round trip = one assistant message and the messages after it up to the next assistant message; what comes before is the opening (task original words, criteria, etc.)
        val starts = pruned.indices.filter { pruned[it].role == Role.Assistant }
        if (starts.isEmpty()) return Compressed(pruned, 0)
        val toolStarts = starts.filter { i -> pruned[i].parts.any { it is Part.ToolCall } }
        if (toolStarts.size <= keep) return Compressed(pruned, 0)
        val cut = toolStarts[toolStarts.size - keep]
        // The action's own screen: the latest full screen read before the fold boundary is not folded, and the diffs left mostly follow it (the diff reads in between were already replaced with placeholders when shortened; under hard compaction they are folded as usual, and the dispatcher then sends the full list);
        val rounds = starts.mapIndexed { k, start -> pruned.subList(start, starts.getOrElse(k + 1) { pruned.size }) }
        val screenRounds = rounds.map(::screenKind)
        val before = starts.count { it < cut }
        // When the screens in the remaining round trips can be understood by themselves (see selfContained), the full one before the boundary is not needed
        val anchor = if (aggressive || !diffScreens || selfContained(pruned.subList(cut, pruned.size))) -1
            else (0 until before).lastOrNull { screenRounds[it] == ScreenKind.FULL } ?: -1

        val out = ArrayList<Message>(pruned.subList(0, starts.first()))
        // Each stretch of consecutive folded round trips gets one summary, placed where that stretch was; the round trips kept in between separate the stretches.
        // When structured there is only one summary, placed where the first stretch was, with the steps of each stretch merged into it in turn
        var block: MutableList<String>? = null
        var blockAt = 0
        var folded = 0
        var steps: StepSummary? = null
        var stepsAt = 0
        fun closeBlock() {
            if (!structured) block?.takeIf { it.isNotEmpty() }?.let { out.add(blockAt, summary(it)) }
            block = null
        }
        starts.takeWhile { it < cut }.forEachIndexed { k, start ->
            val end = starts.getOrElse(k + 1) { pruned.size }
            val round = pruned.subList(start, end)
            // One round at most executes one action, but a task_progress mistakenly written as a call may come before it:
            // judge whether to keep by the action really executed, otherwise this round would be folded together with the user's answer
            val call = round.first().parts.firstActionCall()
            if (tools.verb(call?.name) in PINNED_VERBS || (anchor >= 0 && k >= anchor && screenRounds[k] != ScreenKind.NONE)) {
                closeBlock()
                out += round
                return@forEachIndexed
            }
            val lines = block ?: mutableListOf<String>().also { block = it; blockAt = out.size }
            out += round.filter { isPinnedContext(it) || it.author == Author.User }.map(ContextBuilder::withoutRuntimeState)
            if (call != null) {
                lines += line(k + 1, call, round)
                folded++
                if (structured) {
                    if (steps == null) stepsAt = blockAt
                    steps = (steps ?: StepSummary(goal(pruned.subList(0, starts.first())))).next(lines.last(), okResults(round), said(round))
                }
            }
        }
        closeBlock()
        steps?.let { out.add(stepsAt, notice(it.render(HEADER))) }
        out += pruned.subList(cut, pruned.size)
        return Compressed(out, folded)
    }

    private enum class ScreenKind { NONE, FULL, DIFF }

    /** Whether the result of this round has a screen: the full element list of observe/list_elements or screen.full true counts as full, and the rest of screen count as diffs. */
    private fun screenKind(round: List<Message>): ScreenKind {
        val verbs = round.flatMap { it.parts }.filterIsInstance<Part.ToolCall>().associate { it.id to tools.verb(it.name) }
        var kind = ScreenKind.NONE
        for (r in round.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()) {
            val obj = (if ("\"elements\":[" in r.content || "\"${ScreenElementTable.KEY}\":[" in r.content || "\"screen\":{" in r.content) parse(r.content) else null) ?: continue
            val screen = obj["screen"] as? JsonObject
            when {
                verbs[r.callId] in OBSERVATIONS && ScreenElementTable.hasRows(obj) -> return ScreenKind.FULL
                screen != null && screen["full"] == JsonPrimitive(true) -> return ScreenKind.FULL
                screen != null -> kind = ScreenKind.DIFF
            }
        }
        return kind
    }

    /**
     * The screens in [kept] can be understood without an earlier screen read: at least one screen that was not shortened, and the base of each diff (`base`) is also in it.
     * Matched by base, so the diff chains of the phone and the web are each counted right; a screen shortened to a placeholder does not count (the model cannot see its content).
     */
    private fun selfContained(kept: List<Message>): Boolean {
        val ids = HashSet<String>()
        val bases = HashSet<String>()
        for (r in kept.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()) {
            val obj = (if ("\"snapshotId\"" in r.content) parse(r.content) else null) ?: continue
            val screens = listOfNotNull(obj.takeIf(ScreenElementTable::hasRows), obj["screen"] as? JsonObject)
            for (s in screens) {
                (s["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let(ids::add)
                (s["base"] as? JsonPrimitive)?.contentOrNull?.let(bases::add)
            }
        }
        return ids.isNotEmpty() && ids.containsAll(bases)
    }

    private fun summary(lines: List<String>) = notice((listOf(HEADER, SUMMARY_REMINDER) + lines).joinToString("\n"))

    private fun notice(text: String) = Message(Role.User, listOf(Part.Text(ContextBuilder.envelope(ContextKind.Notice, SUMMARY_SOURCE, text))), Author.Aira)

    /** The user's original words in the opening (the one not in a context shell). */
    private fun goal(head: List<Message>): String = head.firstOrNull { it.author == Author.User }
        ?.parts?.filterIsInstance<Part.Text>()?.firstOrNull()?.text?.replace('\n', ' ')?.trim()?.let { if (it.length <= GOAL_LIMIT) it else it.take(GOAL_LIMIT) + "…" }
        .orEmpty()

    /** The tool results of this round that succeeded. */
    private fun okResults(round: List<Message>): List<JsonObject> = round.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()
        .filter { !it.isError }.mapNotNull { parse(it.content) }.filter { (it["ok"] as? JsonPrimitive)?.booleanOrNull != false }

    /** What the model said this round. */
    private fun said(round: List<Message>): String? =
        round.first().parts.filterIsInstance<Part.Text>().joinToString(" ") { it.text }.trim().takeIf { it.isNotEmpty() }

    /** Context kept with the round when folding (reference material, skills and so on, see [ContextKind.pinned]). */
    private fun isPinnedContext(m: Message) = ContextBuilder.kindOf(m)?.pinned == true


    private fun line(step: Int, call: Part.ToolCall, round: List<Message>): String {
        val target = target(parse(call.argsJson))?.let { "(${clip(it)})" }.orEmpty()
        val result = round.firstNotNullOfOrNull { m ->
            m.parts.firstNotNullOfOrNull { (it as? Part.ToolResult)?.takeIf { r -> r.callId == call.id } }
        }
        // A screen read leaves a screenshot id, and after folding view_past_screens can still look back
        // The screen (screen) carried by a write action's result also has a screenshot id; when no screen is carried, the picture id attached after the action is at the top level of the result
        val shot = result?.let { parse(it.content) }?.let { o -> if (tools.verb(call.name) in OBSERVATIONS) o["screenshotId"] else (o["screen"] as? JsonObject)?.get("screenshotId") ?: o["screenshotId"] }
            ?.let { it as? JsonPrimitive }?.contentOrNull?.let { " #$it" }.orEmpty()
        return "Step $step ${clip(call.name)}$target$shot → ${outcome(result)}"
    }

    private fun outcome(r: Part.ToolResult?): String {
        r ?: return NO_RESULT
        val obj = parse(r.content)
        if (obj == null) {
            // Not JSON: on an error, if the error code can be recognised, write the error code
            val code = r.content.trim().takeIf { CODE.matches(it) }
            return if (r.isError) code ?: FAILED else APPLIED
        }
        fun s(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull
        return when {
            // Only the error code counts; the explanation text may be long or short and does not go into the summary
            r.isError || (obj["ok"] as? JsonPrimitive)?.booleanOrNull == false -> (s("error") ?: s("reason"))?.takeIf { CODE.matches(it) } ?: FAILED
            (obj["changed"] as? JsonPrimitive)?.booleanOrNull == false -> UNCHANGED
            else -> APPLIED
        }
    }

    private fun target(args: JsonObject?): String? {
        args ?: return null
        TARGET_KEYS.forEach { k -> (args[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it } }
        val x = (args["x"] as? JsonPrimitive)?.contentOrNull
        val y = (args["y"] as? JsonPrimitive)?.contentOrNull
        return if (x != null && y != null) "$x,$y" else null
    }

    private fun clip(s: String): String {
        val one = s.replace('\n', ' ').trim()
        return if (one.length <= TARGET_LIMIT) one else one.take(TARGET_LIMIT) + "…"
    }

    private fun parse(json: String): JsonObject? = try {
        Json.parseToJsonElement(json.ifBlank { "{}" }) as? JsonObject
    } catch (e: SerializationException) {
        null
    }

    companion object {
        const val HEADER = "Earlier steps (compressed):"
        const val SUMMARY_REMINDER = "Only the latest user message is the current task, and the tools are still available; earlier user messages are for reference only."
        private const val SUMMARY_SOURCE = "earlier steps"
        const val AGGRESSIVE_KEEP = 6
        /**
         * The ratio the estimate is multiplied by when there is no real usage to calibrate with yet. The rough estimate is often low for English and JSON (the tokenizer cuts finer), so better to compact a little early than to overflow first and then compress hard.
         */
        const val UNCALIBRATED_SCALE = 1.2
        private const val APPLIED = "applied"
        private const val UNCHANGED = "no change"
        private const val FAILED = "failed"
        private const val NO_RESULT = "no result"
        private const val TARGET_LIMIT = 20
        private const val GOAL_LIMIT = 120
        private val CODE = Regex("[a-z][a-z0-9_:]{0,63}")
        /** The result of handing back, follow-ups and confirmations (whether the answer is a tool result or a following user message) is kept whole. */
        private val OBSERVATIONS = setOf(Verb.Observe, Verb.ListElements)
        private val PINNED_VERBS = setOf(Verb.HandToUser, Verb.AskUser, Verb.RequestConfirmation)
        private val TARGET_KEYS = listOf("target", "text", "package", "query", "direction", "key", "name", "ref", "seconds")
    }
}
