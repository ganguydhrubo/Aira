package com.ganguydhrubo.aira.core.safety.guard

import com.ganguydhrubo.aira.core.prompt.Feedback
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.floor

enum class Severity(val wire: String) { Warn("warn"), Stop("stop") }

/**
 * One guard conclusion. A nudge ([Severity.Warn]) carries [nudge]: a paragraph (sent to the model) that says where it is stuck and gives a few ways out; a stop has none.
 */
data class GuardVerdict(val code: String, val severity: Severity, val evidence: JsonObject, val nudge: String? = null) {
    fun toJson(): JsonObject = buildJsonObject {
        put("code", code); put("severity", severity.wire); put("evidence", evidence)
        nudge?.let { put("nudge", it) }
    }
}

/** Stable serialization with sorted keys, so the argument order does not affect the signature. */
private fun stable(e: JsonElement): String = when (e) {
    is JsonObject -> e.keys.sorted().joinToString(",", "{", "}") { "${JsonPrimitive(it)}:${stable(e[it]!!)}" }
    is JsonArray -> e.joinToString(",", "[", "]") { stable(it) }
    else -> e.toString()
}

private fun num(e: JsonElement?): Double? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

private val SWIPE_KEYS = listOf("startX", "startY", "endX", "endY")

/** Action signature: ignores reason, rounds coordinates to 50, and records only the direction of a swipe. */
fun actionSignature(tool: String, args: JsonObject): String {
    val n = args.toMutableMap()
    n.remove("reason")
    val x = num(n["x"]); val y = num(n["y"])
    if (x != null && y != null) {
        n["x"] = JsonPrimitive(floor(x / 50).toLong())
        n["y"] = JsonPrimitive(floor(y / 50).toLong())
    }
    val s = SWIPE_KEYS.map { num(n[it]) }
    if (s.all { it != null }) {
        val dx = s[2]!! - s[0]!!; val dy = s[3]!! - s[1]!!
        val vertical = abs(dy) >= abs(dx)
        n["swipeDirection"] = JsonPrimitive("${if (vertical) "V" else "H"}${if ((if (vertical) dy else dx) < 0) "-" else "+"}")
        SWIPE_KEYS.forEach { n.remove(it) }
    }
    return "$tool|${stable(JsonObject(n))}"
}

/**
 * One operation guard per task. It only nudges, and finally stops, when an action really has no effect, repeated reads give nothing new, or tools keep failing.
 * The same tap/scroll and an already-seen screen fingerprint do not by themselves mean the task is stalled; a new page or newly read content clears the no-progress counts.
 */
class OperationGuards(private val stepBudget: Int? = null) {

    private var frameId: String? = null
    private var frameHash: Long? = null
    private var acted = false
    /** The previous action already had its "has effect or not" recorded from the actual effect it reported: the following screen is not counted again by fingerprint. */
    private var effectNoted = false

    /** Number of consecutive actions with no effect. */
    private var unchanged = 0
    private var unchangedWarnedAt = 0
    /** Within the same run of no-effect actions, how many were taps made when the tree could not show the operable positions; a lone scroll to the end does not borrow this evidence to stop early. */
    private var treeBlindActions = 0

    /** Every screen state reached (element-table fingerprint). */
    private val seenStates = HashSet<Long>()
    /** Since the last new state, the number of returns to each state and the threshold already nudged up to. */
    private val visits = HashMap<Long, Int>()
    private val visitsWarnedAt = HashMap<Long, Int>()
    /** The states seen in order (adjacent ones differ), the most recent few. */
    private val trail = ArrayDeque<Long>()
    private var cycleWarnedAt = 0
    /** Number of actions done since the last new state. */
    private var sinceNewState = 0
    private var sinceNewWarnedAt = 0

    /** Counts of the task; [epoch] goes up each time the screen changes, which voids the counts of each read. */
    private val reads = GuardScope(canStop = true)
    /** Remembers what was read across pages; when returning to the same page, old content is not counted as new progress of the task. */
    private val taskReads = HashSet<Long>()
    private var epoch = 0

    private var consecutiveFailures = 0
    private var unrecoverableFailures = 0
    private val recentFailures = ArrayDeque<JsonObject>()

    var stop: GuardVerdict? = null
        private set
    val unchangedFrames: Int get() = unchanged
    var progressVersion: Long = 0
        private set

    /** A nudge attaches where it is stuck (the guard.<code> line, filled with [count]) and the ways out; a stop attaches none. */
    private fun verdict(code: String, severity: Severity, evidence: JsonObject, count: Int, waysOut: Boolean = true, period: Int? = null): List<GuardVerdict> {
        val nudge = if (severity == Severity.Warn) listOfNotNull(
            if (period != null) Feedback.format(LEADS.getValue(code), "count" to count, "states" to period) else Feedback.format(LEADS.getValue(code), "count" to count),
            Feedback["guard.ways_out"].takeIf { waysOut },
        ).joinToString(" ") else null
        val v = GuardVerdict(code, severity, evidence, nudge)
        if (severity == Severity.Stop) stop = v
        return listOf(v)
    }

    private fun <T> ArrayDeque<T>.pushCapped(v: T, cap: Int = 10) { addLast(v); if (size > cap) removeFirst() }

    /** Kept as the entry point; the action signature does not take part in the stall decision. */
    fun beforeAction(tool: String, args: JsonObject, diagnostic: Boolean = false, scope: GuardScope = reads): List<GuardVerdict> {
        // The same action can read new content page by page; the action signature alone cannot tell that the task is stalled.
        return emptyList()
    }

    /** An action that changes the screen is about to run. */
    fun noteAction() {
        acted = true
        effectNoted = false
        sinceNewState += 1
    }

    /**
     * The actual effect the action reported (the kind of effect, see core.uistate.EffectKind): no_effect counts one "no effect";
     * a clear change, a changed app or a changed page restarts the count; a small local change also restarts it.
     * When there are two [treeBlind] in the same run of no-effect actions it nudges first, and at three in total it stops: even the picture shows no visible change,
     * so the control tree cannot be used to find hidden state and the model should not keep trying different coordinates. With only one empty-tree evidence the normal ladder still applies,
     * so earlier unrelated no-effect actions such as scrolling to the end are not taken as evidence that "injection is not responding".
     */
    fun effect(kind: String, treeBlind: Boolean = false): List<GuardVerdict> {
        effectNoted = true
        when (kind) {
            NO_EFFECT -> {
                unchanged += 1
                if (treeBlind) treeBlindActions += 1
            }
            else -> { resetNoEffect(); return emptyList() }
        }
        return noProgress()
    }

    private fun resetNoEffect() {
        unchanged = 0
        unchangedWarnedAt = 0
        treeBlindActions = 0
    }

    private fun noProgress(): List<GuardVerdict> {
        if (treeBlindActions >= 2) {
            return verdict("no_progress", if (unchanged >= 3) Severity.Stop else Severity.Warn, buildJsonObject {
                put("unchanged", unchanged); put("treeBlind", true); put("treeBlindActions", treeBlindActions)
            }, unchanged)
        }
        val rung = GuardRules.climb(unchanged, GuardRules.NO_EFFECT_LADDER, unchangedWarnedAt, canStop = true) ?: return emptyList()
        unchangedWarnedAt = rung.threshold
        return verdict("no_progress", rung.severity, buildJsonObject { put("unchanged", unchanged) }, unchanged)
    }

    /**
     * The model got a screen (from reading the screen, or carried in an action result); [hash] is its fingerprint. Only "the screen is the same after acting" counts as no effect
     * (an action that already reported its effect is not counted again); merely looking again does not count. The state reached after an action is also used to see returns to the same state, loops, and never reaching a new state.
     */
    fun frame(id: String, hash: Long): List<GuardVerdict> {
        if (frameId == id) return emptyList()
        val same = frameHash == hash
        val didAct = acted
        val noted = effectNoted
        acted = false
        effectNoted = false
        frameId = id
        frameHash = hash
        val out = mutableListOf<GuardVerdict>()
        if (!same) {
            pageChanged()
            if (trail.lastOrNull() != hash) {
                trail.addLast(hash)
                while (trail.size > TRAIL_KEEP) trail.removeFirst()
            }
            if (seenStates.add(hash)) progress() else out += arrived(hash)
            out += cycle()
        }
        if (didAct && !noted) {
            if (same) { unchanged += 1; out += noProgress() } else resetNoEffect()
        }
        // An old screen alone does not prove failure; it only reminds the model to assess whether there is new content or to change route.
        if (didAct) out += noNewState()
        return out
    }

    /** After an action, a state that was already reached is reached again. While looping, [cycle] speaks, so it is not repeated here. */
    private fun arrived(hash: Long): List<GuardVerdict> {
        val n = (visits[hash] ?: 1) + 1
        visits[hash] = n
        if (GuardRules.cycle(trail.toList()) != null) return emptyList()
        val rung = GuardRules.climb(n, GuardRules.sameStateLadder(stepBudget), visitsWarnedAt[hash] ?: 0, canStop = true) ?: return emptyList()
        visitsWarnedAt[hash] = rung.threshold
        return verdict("same_state", rung.severity, buildJsonObject { put("visits", n) }, n)
    }

    private fun cycle(): List<GuardVerdict> {
        val c = GuardRules.cycle(trail.toList())
        if (c == null) { cycleWarnedAt = 0; return emptyList() }
        val rung = GuardRules.climb(c.rounds, GuardRules.cycleLadder(stepBudget), cycleWarnedAt, canStop = true) ?: return emptyList()
        cycleWarnedAt = rung.threshold
        return verdict("state_cycle", rung.severity, buildJsonObject { put("states", c.period); put("rounds", c.rounds) }, c.rounds, period = c.period)
    }

    private fun noNewState(): List<GuardVerdict> {
        val rung = GuardRules.climb(sinceNewState, GuardRules.noNewStateLadder(stepBudget), sinceNewWarnedAt, canStop = false) ?: return emptyList()
        sinceNewWarnedAt = rung.threshold
        return verdict("no_new_state", rung.severity, buildJsonObject { put("actions", sinceNewState) }, sinceNewState)
    }

    /**
     * One screen read / web page read / page script: reading again and again while the screen is unchanged and no effective action was done, finding nothing new (what is being looked for is not on this page).
     * [fresh] true means this read got content not read before (such as a full-page read starting from a different point); it does not count as a re-read.
     * Reading with different tools or different scripts also counts: the page has not changed, so the answer is what is already on the page.
     * When [window] is given, counting is done separately inside it (reads inside one page-script call) and the counts of the task are not touched.
     */
    fun read(tool: String, fresh: Boolean, window: GuardScope = reads, fingerprint: Long? = null): List<GuardVerdict> {
        if (fresh) {
            if (fingerprint == null || taskReads.add(fingerprint)) progress()
            return emptyList()
        }
        window.sync(epoch)
        window.rereads += 1
        val n = window.rereads
        val rung = GuardRules.climb(n, GuardRules.REREAD_LADDER, window.warnedAt, window.canStop) ?: return emptyList()
        window.warnedAt = rung.threshold
        return verdict("read_loop", rung.severity, buildJsonObject {
            put("tool", tool); put("rereadsOfUnchangedPage", n)
        }, n)
    }

    /** Whether this read result is the first time it was read since the screen last changed. */
    fun firstSeen(fingerprint: Long, window: GuardScope = reads): Boolean {
        window.sync(epoch)
        return window.seen.add(fingerprint)
    }

    /** The screen changed (or an effective action was done): what was read before no longer counts (the counts of all reads are voided together). */
    fun pageChanged() {
        epoch += 1
    }

    private fun progress() {
        progressVersion += 1
        resetNoEffect()
        sinceNewState = 0
        sinceNewWarnedAt = 0
        if (stop?.code == "no_progress" || stop?.code == "read_loop") stop = null
    }

    fun result(tool: String, content: JsonObject, neutral: Boolean = false): List<GuardVerdict> {
        val ok = (content["ok"] as? JsonPrimitive)?.booleanOrNull
        val countsAsFailure = (content["counts_as_failure"] as? JsonPrimitive)?.booleanOrNull
        if (neutral || countsAsFailure == false || ok != false) {
            consecutiveFailures = 0
            unrecoverableFailures = 0
            return emptyList()
        }
        val recoverable = (content["recoverable"] as? JsonPrimitive)?.booleanOrNull != false
        consecutiveFailures += 1
        if (!recoverable) unrecoverableFailures += 1
        recentFailures.pushCapped(buildJsonObject {
            put("tool", tool); put("recoverable", recoverable)
            (content["error"] as? JsonPrimitive)?.takeIf { it.isString }?.let { put("error", it.content) }
        })
        val severity = GuardRules.failures(consecutiveFailures, unrecoverableFailures) ?: return emptyList()
        return verdict("too_many_failures", severity, buildJsonObject {
            put("consecutive", consecutiveFailures)
            put("unrecoverable", unrecoverableFailures)
            put("recent", JsonArray(recentFailures.toList().takeLast(5)))
        }, consecutiveFailures, waysOut = consecutiveFailures >= GuardRules.FAILURE_WAYS_OUT || unrecoverableFailures > 0)
    }

    private companion object {
        const val NO_EFFECT = "no_effect"
        /** How many recent states to remember (enough to see the longest loop safety net). */
        const val TRAIL_KEEP = 64

        /** The opening sentence of each nudge that says where it is stuck (prompts/feedback/tools.md). */
        val LEADS = mapOf(
            "repeating_action" to "guard.repeating_action", "no_progress" to "guard.no_progress", "same_state" to "guard.same_state",
            "state_cycle" to "guard.state_cycle", "no_new_state" to "guard.no_new_state", "read_loop" to "guard.read_loop",
            "too_many_failures" to "guard.too_many_failures",
        )
    }
}

/**
 * One scope of counts: the most recent action signatures (repeated operations), the fingerprints of results read, and how many times an unchanged page was read again.
 * With [canStop] false it only nudges and never stops the task. The read counts are voided and restarted when the screen changes ([OperationGuards.pageChanged]).
 */
class GuardScope(val canStop: Boolean) {
    internal val loop = ArrayDeque<String>()
    internal var loopWarnedAt = 0
    internal val seen = HashSet<Long>()
    internal var rereads = 0
    internal var warnedAt = 0
    private var epoch = 0

    internal fun sync(now: Int) {
        if (now == epoch) return
        epoch = now
        seen.clear(); rereads = 0; warnedAt = 0
    }
}
