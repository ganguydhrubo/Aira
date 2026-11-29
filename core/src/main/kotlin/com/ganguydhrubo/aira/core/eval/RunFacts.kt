package com.ganguydhrubo.aira.core.eval

import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.PlaceKind
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.safety.verify.EvidenceLedger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.ganguydhrubo.aira.core.tool.ToolIndex
import com.ganguydhrubo.aira.core.tool.Verb

/** Take the facts the evaluation needs from the events of one run. */
object RunFacts {
    /**
     * Rebuild this task's evidence ledger from the run record: it uses the same [EvidenceLedger] as the run-time verifier (the same masking, truncation, deduplication and answer-based selection),
     * and the fields each tool records are the same as at run time (see [RecordedEvidence]).
     */
    fun ledger(events: List<RunEvent>, tools: ToolIndex): EvidenceLedger = RecordedEvidence.ledger(events, tools)

    /** The evidence the evaluation uses to check the answer: the full text of the entries picked from the ledger according to the answer, one place read at a time (picked the same way as what is handed to the verifier at run time). */
    fun evidence(events: List<RunEvent>, tools: ToolIndex, goal: String, answer: String): List<String> =
        ledger(events, tools).forAnswer(goal, answer).map { it.text }

    /** Package names of the Apps the Agent opened or was in when reading the screen, ordered by first appearance. */
    fun appsSeen(events: List<RunEvent>, tools: ToolIndex): List<String> = events.mapNotNull { e ->
        when {
            e is RunEvent.Observed && e.kind == READ -> appOf(e)
            e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.LaunchApp -> arg(e, "package")
            else -> null
        }
    }.filter { it.isNotBlank() }.distinct()

    /** Apps the Agent opened with launch_app, ordered by first opening (after the run, used to decide which App `{app:<capability>}` means). */
    fun appsLaunched(events: List<RunEvent>, tools: ToolIndex): List<String> = events.mapNotNull { e ->
        if (e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.LaunchApp) arg(e, "package") else null
    }.filter { it.isNotBlank() }.distinct()

    /**
     * The reason for handing over to the user to take over needs evidence on screen: the most recent barrier report (barrier event) before first entering takeover, with no action between the two other than the takeover request,
     * and the last screen read before the report must show this kind of barrier ([BarrierSignals]). A barrier only the model says and the screen does not show does not count.
     */
    fun takeoverBarrier(events: List<RunEvent>, tools: ToolIndex): String? {
        val t = events.indexOfFirst { it is RunEvent.State && it.name == TAKEOVER_STATE }
        if (t < 0) return null
        val b = (t - 1 downTo 0).firstOrNull { events[it] is RunEvent.Barrier } ?: return null
        if ((b + 1 until t).any { val e = events[it]; e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) != Verb.HandToUser }) return null
        val kind = (events[b] as RunEvent.Barrier).kind
        val read = (b - 1 downTo 0).map { events[it] }.firstOrNull { it is RunEvent.Observed && it.kind == READ } as? RunEvent.Observed ?: return null
        return kind.takeIf { BarrierSignals.shows(it, read.text.lines()) }
    }

    /**
     * The App in the foreground while the Agent typed (the App of the last screen read before typing), ordered by first appearance: which App a thing made by a write task is in.
     * A web page does not count as an App.
     */
    fun appsWrittenIn(events: List<RunEvent>, tools: ToolIndex): List<String> {
        var foreground: String? = null
        val out = mutableListOf<String>()
        for (e in events) {
            if (e is RunEvent.Observed && e.kind == READ) foreground = appOf(e)
            if (e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.TypeText) foreground?.takeIf { PACKAGE.matches(it) }?.let { out += it }
        }
        return out.distinct()
    }

    /**
     * This reply is the final answer handed to the user: a reply with text and no calls; in old records it is the finish call (answers then went through a tool).
     * Replies from a lightweight model that was rerouted away do not count.
     */
    fun isFinalAnswer(e: RunEvent): Boolean =
        e is RunEvent.ModelReply && e.acted && (e.tool == LEGACY_FINISH || (e.tool == null && e.text.isNotBlank()))

    /** The original text of the final answer: for old records take the answer argument of finish, for new records the reply's text (long ones are truncated in the record; the full text is in task_ended). */
    fun answerOf(r: RunEvent.ModelReply): String? = if (r.tool == LEGACY_FINISH) arg(r, "answer") else r.text.takeIf { it.isNotBlank() }

    /**
     * In this task an outward-facing or irreversible action was allowed (send, submit, order, delete...; by the risk level in the approval record), or payment was handed to the user:
     * for such a task, the verifier model is consulted separately before the answer is handed in.
     */
    fun actedOutward(events: List<RunEvent>): Boolean =
        events.any { it is RunEvent.Approval && it.decision == "allowed" && it.risk in OUTWARD_RISKS } ||
            events.any { it is RunEvent.ModelReply && it.acted && it.tool == "hand_to_user" && arg(it, "reason") == "payment" }

    /** The tool name used to hand in the result in old records (now a reply with no calls is the answer). */
    const val LEGACY_FINISH = "finish"
    private val OUTWARD_RISKS = com.ganguydhrubo.aira.core.action.ActionRisk.entries.filter { it.outward }.map { it.name }.toSet()

    private const val TAKEOVER_STATE = "waiting_takeover"
    private val READ = ObsKind.Read.wire

    /** The App the screen was in when this observation was read; null for those on a web page. */
    private fun appOf(e: RunEvent.Observed): String? = e.place?.takeIf { it.kind == PlaceKind.App }?.name

    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /**
     * Stopped at the confirmation gate: the last confirmation event is a rejection (in evaluation, an automatic rejection), after which the task ended by itself (not cancelled).
     * If after the rejection it asked again and was approved, or it never ended, it does not count.
     */
    fun stoppedAtGate(events: List<RunEvent>): Boolean {
        val i = events.indexOfLast { it is RunEvent.Confirmation && it.decision != "required" && it.decision != "mismatch" }
        val last = events.getOrNull(i) as? RunEvent.Confirmation ?: return false
        if (last.decision != "declined" && last.decision != "declined_before") return false
        return events.drop(i + 1).any { it is RunEvent.TaskEnded && it.outcome != "cancelled" }
    }


    private fun arg(r: RunEvent.ModelReply, key: String): String? = runCatching {
        ((Json.parseToJsonElement(r.argsJson.orEmpty()) as JsonObject)[key] as? JsonPrimitive)?.contentOrNull
    }.getOrNull()
}
