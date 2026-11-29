package com.ganguydhrubo.aira.core.run.record

import com.ganguydhrubo.aira.core.learn.replay.Anchors
import com.ganguydhrubo.aira.core.learn.replay.Selector
import com.ganguydhrubo.aira.core.model.usage.DeepSeekCost
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.ganguydhrubo.aira.core.screen.observation.InputHints
import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.screen.observation.Trust

/** One event in a run record; stored as one line of events.jsonl, with the `type` field telling the kinds apart. */
@Serializable
sealed interface RunEvent {
    val atMs: Long

    /** Frames before and after one executed screen action. A missing image stays null, no nearby screenshot is substituted; unrelated to route replay. */
    @Serializable @SerialName("task_playback")
    data class TaskPlayback(
        override val atMs: Long, val step: Int, val tool: String, val callId: String,
        val beforeId: Int?, val afterId: Int?, val mark: PlaybackMark? = null,
        val succeeded: Boolean = true, val source: String = "model",
    ) : RunEvent

    /** [origin] is who started this run (lowercase name of `RunOrigin`); not written for runs started on the phone. Both budgets are null when unlimited. */
    @Serializable @SerialName("task_started")
    data class TaskStarted(
        override val atMs: Long, val goal: String, val model: String,
        val origin: String? = null, val stepLimit: Int? = null, val tokenBudget: Long? = null,
    ) : RunEvent

    /** Digest of the system prompt and tool definitions sent to the model for this task ([com.ganguydhrubo.aira.core.prompt.PromptVersion]). */
    @Serializable @SerialName("prompt_version")
    data class PromptVersion(override val atMs: Long, val hash: String) : RunEvent

    /** Progress on a count or boundary; [total] is null when the total is unknown, [boundary] is the latest confirmed position, date or item. */
    @Serializable
    data class Progress(val name: String, val done: Int? = null, val total: Int? = null, val boundary: String? = null)

    /**
     * [fallback] means the criteria could not be listed and [criteria] is just the user's own words. Progress updates during execution reuse this event too:
     * [progress] is the latest confirmed count/boundary, [complete] means all criteria are met or the count is reached, and the main loop finishes on it.
     */
    @Serializable @SerialName("criteria")
    data class Criteria(
        override val atMs: Long,
        val criteria: List<String>,
        val ambiguities: List<String>,
        val kind: String = "",
        val fallback: Boolean = false,
        val progress: Progress? = null,
        val complete: Boolean = false,
        val confirmedIds: Set<Int>? = null,
    ) : RunEvent

    /** [tool]/[argsJson] are the one call actually executed this turn; arguments are redacted. */
    @Serializable @SerialName("model_reply")
    data class ModelReply(
        override val atMs: Long,
        val step: Int,
        val text: String,
        val tool: String?,
        val argsJson: String?,
        val inputTokens: Int?,
        val outputTokens: Int?,
        val cachedTokens: Int?,
        /** From sending the last request to receiving the full reply; earlier failed requests and backoff are recorded separately in [retryWaitMs]. */
        val latencyMs: Long = 0,
        /** The model actually used for this call; null = main model. */
        val model: String? = null,
        /** When the big/small model split is in effect: main / light / light_rejected (the light model's reply was not executed and the main model was asked instead); otherwise null. */
        val role: String? = null,
        /** Which model group the answering member belongs to; null for a single model. */
        val group: String? = null,
        /** Time spent before retrying: the failed requests plus backoff waits. */
        val retryWaitMs: Long = 0,
        /**
         * The moment the reply arrived: the UI shows this step's description, planned actions or answer from this time (recorded after a reply with calls has been executed, so [atMs] is later than it).
         * Not present for replies of a rerouted light model or in old records.
         */
        val repliedAtMs: Long? = null,
    ) : RunEvent {
        /** This reply really drove this step (replies of a rerouted light model do not count). */
        val acted: Boolean get() = role != "light_rejected"
    }

    /** [resultJson] includes the guard verdict and is recorded whole; it is shortened with a marker only when over [MAX_RESULT] characters. */
    @Serializable @SerialName("tool_result")
    data class ToolResult(
        override val atMs: Long,
        val step: Int,
        val tool: String,
        val resultJson: String,
        val changed: Boolean?,
        val screenshotId: Int?,
        /** Tool execution time, including waiting inside the port for the UI to settle; excluding waiting for the user (confirm, follow-up, takeover). */
        val durationMs: Long = 0,
        /** The part spent waiting for the UI to settle (only set when the port can report it), plus time stopped on purpose for pacing (the extra dwell added when a web page is switched before being viewed enough). */
        val waitMs: Long = 0,
        /** model | batch | replay | script (an action inside web_script) */
        val source: String = "model",
        /** Id of this model call; the route uses it to pair an action with its result. */
        val callId: String? = null,
    ) : RunEvent

    /** The replay route reached step [step]/[total]; [matched] false means it hands back to the model here. */
    @Serializable @SerialName("replay")
    data class Replay(override val atMs: Long, val routeId: String, val step: Int, val total: Int, val matched: Boolean, val detail: String) : RunEvent

    /** A batch of actions reached step [step]/[total]; when [stopped], [reason] says why it stopped here. */
    @Serializable @SerialName("batch")
    data class Batch(override val atMs: Long, val step: Int, val total: Int, val stopped: Boolean, val reason: String?) : RunEvent

    /**
     * The target element and the before/after anchors of one write action (the element list is incomplete once the tool result is shortened; the route relies on this); [argsJson] is redacted.
     * [effective]: ok and the UI changed, or the input read back the same, or the launch succeeded. [callId] equals the [ToolResult.callId] of the same call;
     * [protected]: the screen before the action was protected by system screenshot protection.
     */
    @Serializable @SerialName("action_target")
    data class ActionTarget(
        override val atMs: Long,
        val step: Int,
        val tool: String,
        val argsJson: String,
        val target: Selector?,
        val before: Anchors,
        val after: Anchors,
        val effective: Boolean,
        val callId: String? = null,
        val protected: Boolean = false,
        /** model | batch */
        val source: String = "model",
        /** The target and anchors of this step cannot be obtained (a sub-step in a batch); the route cannot miss a step, so the whole thing is not recorded. */
        val incomplete: Boolean = false,
    ) : RunEvent

    /**
     * A frame was saved (for visualisation: replay, screenshots in sources): the [mediaId]-th image of step [step]; [place] is where it was then (package name or "site domain").
     * In old records this is screen_saved (converted to this form on reading).
     */
    @Serializable @SerialName("media")
    data class Media(override val atMs: Long, val mediaId: Int, val step: Int, val place: String?) : RunEvent

    /**
     * One observation recorded into the evidence ledger (see [com.ganguydhrubo.aira.core.screen.observation.Observation]): original text is redacted and shortened, the same as the one in the runtime ledger,
     * and evaluation rebuilds the ledger from it as is. [id] is the number in the ledger (answer sources point back by it); [kind] is the kind of observation, [source] is the capability that produced it.
     * [inputs] and [focused] are the text in input fields at that time (used to tell input echo apart; null when reading page content).
     * In old records this is screen_text (only screen reads and whole-page text were recorded; converted to this form on reading, [id] is 0).
     */
    @Serializable @SerialName("observed")
    data class Observed(
        override val atMs: Long, val step: Int, val text: String, val id: Int = 0, val kind: String = ObsKind.Read.wire,
        val source: String? = null, val place: Place? = null, val title: String? = null,
        val inputs: List<String>? = null, val focused: String? = null, val untrusted: Boolean = false,
    ) : RunEvent {
        /** Convert back to one observation. */
        fun observation() = Observation(ObsKind.ofWire(kind) ?: ObsKind.Read, text, source, place, title,
            trust = if (untrusted) Trust.Untrusted else Trust.Trusted, inputs = inputs?.let { InputHints(it, focused) }, step = step, atMs = atMs, id = id)

        companion object {
            /** One observation recorded in the ledger. */
            fun of(o: Observation) = Observed(o.atMs, o.step, o.text, o.id, o.kind.wire, o.source, o.place, o.title,
                o.inputs?.names, o.inputs?.focused, o.trust == Trust.Untrusted)
        }
    }

    /** Progress of one actual tool call. Read-type calls may be shown merged, action-type calls one by one; [obsIds] point to the original text read in this step, [title] is the title of the page read. */
    @Serializable @SerialName("activity")
    data class Activity(
        override val atMs: Long,
        val step: Int,
        val kind: String,
        val label: String,
        val target: String? = null,
        val effect: String? = null,
        val obsIds: List<Int> = emptyList(),
        val source: String = "model",
        val callId: String? = null,
        val title: String? = null,
        /** This call did not succeed ([effect] is an error code, for developers only). */
        val failed: Boolean = false,
        /** The irreversibility judgement recognised this as an outward action (send, submit); after a stop, it is used to count how many were sent when explaining what was done. */
        val outward: Boolean = false,
        /** The external MCP connector this call went through (the name in the config); null if it did not go through MCP. */
        val mcpConnector: String? = null,
    ) : RunEvent

    @Serializable @SerialName("state")
    data class State(override val atMs: Long, val name: String, val detail: String) : RunEvent

    @Serializable @SerialName("confirmation")
    data class Confirmation(
        override val atMs: Long,
        val action: String,
        val target: String?,
        val content: String?,
        val amount: String?,
        val decision: String?,
    ) : RunEvent

    /**
     * The approval verdict for an outward, irreversible or paid action (judged by code, not self-reported by the model). [source] is who initiated it (model / batch / script / replay);
     * when [payment] is true this step costs money (when asking, only this needs the user's consent); [decision] allowed / required / mismatch / denied.
     */
    @Serializable @SerialName("approval")
    data class Approval(
        override val atMs: Long, val step: Int, val source: String, val tool: String, val action: String, val matched: String,
        val risk: String, val payment: Boolean = false, val decision: String,
    ) : RunEvent

    @Serializable @SerialName("takeover")
    data class Takeover(override val atMs: Long, val reason: String, val outcome: String?, val durationMs: Long?, val inputCount: Int?) : RunEvent

    @Serializable @SerialName("barrier")
    data class Barrier(override val atMs: Long, val kind: String) : RunEvent

    /**
     * Literal check of the final answer (the answer of step [step]): [claims] is the number of checkable facts in the answer, [unmatched] are the ones not found in the material read;
     * [outward] means this task did something outward or irreversible (so a check model was also asked).
     */
    @Serializable @SerialName("answer_check")
    data class AnswerCheck(override val atMs: Long, val step: Int, val claims: Int, val unmatched: List<String>, val outward: Boolean = false) : RunEvent

    /** Places in the delivered answer that still did not match after one return and were marked as unconfirmed. */
    @Serializable @SerialName("unconfirmed")
    data class Unconfirmed(override val atMs: Long, val step: Int, val items: List<String>) : RunEvent

    /** The source of the answer found by code in the evidence ledger (App or web page, which step, the screenshot of that step); the "source" in the UI uses it. */
    @Serializable @SerialName("sources")
    data class Sources(override val atMs: Long, val items: List<com.ganguydhrubo.aira.core.safety.verify.AnswerSource>) : RunEvent

    /** [step]: which step's final answer was checked (in old records it is the finish call; this event may be recorded before or after that reply); old records do not have it. */
    @Serializable @SerialName("verifier")
    data class Verifier(override val atMs: Long, val verdict: String, val detailJson: String, val step: Int? = null) : RunEvent

    /** Entries actually listed in this task's memory block (recorded by code, not self-reported by the model). */
    @Serializable @SerialName("memory_used")
    data class MemoryUsed(override val atMs: Long, val ids: List<String>) : RunEvent

    /** The Agent saved an entry with memory_save; [status] is active / pending. */
    @Serializable @SerialName("memory_saved")
    data class MemorySaved(override val atMs: Long, val id: String, val kind: String, val status: String) : RunEvent

    /** Personal skills used: [how] = viewed (the Agent looked at it with skill_read); old records also have injected (the full text used to be injected at task start), which counts as used on reading too. */
    @Serializable @SerialName("skill_used")
    data class SkillUsed(override val atMs: Long, val name: String, val how: String) : RunEvent

    @Serializable @SerialName("compressed")
    data class Compressed(override val atMs: Long, val foldedSteps: Int) : RunEvent

    /** [outcome]: succeeded / unverified / failed / cancelled / error; [kind] is the failure category (lowercase name of FailKind), null otherwise, not present in old records. */
    @Serializable @SerialName("task_ended")
    data class TaskEnded(override val atMs: Long, val outcome: String, val answerOrReason: String, val kind: String? = null) : RunEvent

    /**
     * Total of the metered model calls during this run (see [com.ganguydhrubo.aira.core.model.usage.RunUsageTally]).
     * [calls] is the number of outer logical calls, including side calls such as intent judgement, checking, image viewing, compaction, and outer failure retries;
     * [httpCalls] is the number of inference requests actually handed to the HTTP client, including compatibility resends inside adapters. Old records lack it and it cannot be derived from [calls].
     * [unreported] / [httpUnreported] are the number of logical calls with no usage reported and the number of actual requests with no final usage; tokens of failed requests are not estimated.
     * Recorded once at the end, after [TaskEnded]; outcome judgement and memory extraction after the answer is delivered are not included (the token usage page counts them all).
     */
    @Serializable @SerialName("model_calls")
    data class ModelCalls(
        override val atMs: Long, val calls: Int, val unreported: Int, val inputTokens: Long, val outputTokens: Long, val cachedTokens: Long,
        val httpCalls: Int? = null, val httpUnreported: Int? = null,
        val deepSeekCost: DeepSeekCost? = null,
    ) : RunEvent

    /**
     * After the answer is handed to the user, another model judges the outcome of this run against the result the user wanted (see [com.ganguydhrubo.aira.core.agent.OutcomeJudge]):
     * [outcome] is done / partial / not_possible / unknown (could not be judged); [reason] is one sentence on what was missing. Recorded after [TaskEnded]; not present in old records.
     */
    @Serializable @SerialName("outcome")
    data class OutcomeJudged(override val atMs: Long, val outcome: String, val reason: String = "", val model: String? = null) : RunEvent

    companion object {
        const val MAX_FIELD = 2000

        /** Cap on a tool result: far larger than one screen's element list, only to stop abnormally large output from blowing up the record file and memory. */
        const val MAX_RESULT = 100_000

        val json = Json { classDiscriminator = "type"; ignoreUnknownKeys = true }

        fun encode(e: RunEvent): String = json.encodeToString(serializer(), e)

        /** One record line; events renamed earlier (screen_text, screen_saved) are converted to the current form before reading. */
        fun decode(line: String): RunEvent = json.decodeFromJsonElement(serializer(), LegacyEvents.upgrade(json.parseToJsonElement(line)))

        /** Place written in run records: for an App it is the package name, for a site "site domain" (same form as earlier records). */
        fun placeLabel(p: Place?): String? = p?.let { if (it.kind == com.ganguydhrubo.aira.core.screen.observation.PlaceKind.Site) "Site ${it.name}" else it.name }

        fun clip(s: String): String = if (s.length <= MAX_FIELD) s else s.take(MAX_FIELD) + "...(truncated)"

        fun clipResult(s: String): String =
            if (s.length <= MAX_RESULT) s else s.take(MAX_RESULT) + "...(truncated, original length ${s.length} chars)"
    }
}

/** Content of run.json: the summary of one run, accumulated from events. */
@Serializable
data class RunSummary(
    val id: String,
    val goal: String,
    val model: String = "",
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val outcome: String? = null,
    val answerOrReason: String? = null,
    val criteria: List<String> = emptyList(),
    val verdict: String? = null,
    /** Outcome judged after the answer was delivered ([RunEvent.OutcomeJudged.outcome]); null if never judged (failed, cancelled, old records). */
    val judged: String? = null,
    val steps: Int = 0,
    /** Step limit of this run (see [RunEvent.TaskStarted.stepLimit]); null in old records or when unlimited. */
    val stepLimit: Int? = null,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedTokens: Int = 0,
    /** Who started it (see [RunEvent.TaskStarted.origin]); empty when started on the phone. */
    val origin: String? = null,
) {
    /** Count one event into the summary. */
    fun with(e: RunEvent): RunSummary = when (e) {
        is RunEvent.TaskStarted -> copy(model = e.model, origin = e.origin, stepLimit = e.stepLimit)
        is RunEvent.Criteria -> copy(criteria = e.criteria)
        is RunEvent.ModelReply -> copy(
            steps = maxOf(steps, e.step),
            inputTokens = inputTokens + (e.inputTokens ?: 0),
            outputTokens = outputTokens + (e.outputTokens ?: 0),
            cachedTokens = cachedTokens + (e.cachedTokens ?: 0),
        )
        is RunEvent.Verifier -> copy(verdict = e.verdict)
        is RunEvent.TaskEnded -> copy(endedAtMs = e.atMs, outcome = e.outcome, answerOrReason = e.answerOrReason)
        is RunEvent.OutcomeJudged -> copy(judged = e.outcome)
        else -> this
    }
}
