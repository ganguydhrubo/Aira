package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.run.trace.RunTrace
import com.ganguydhrubo.aira.core.action.ConfirmDecision
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelNeed
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.StreamingChatModel
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.model.Usage
import com.ganguydhrubo.aira.core.net.RateLimitGovernor
import com.ganguydhrubo.aira.core.run.record.Redactor
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.tool.parseArgs
import kotlinx.coroutines.CancellationException
import com.ganguydhrubo.aira.core.model.usage.ConversationMeter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One model call: history is only appended, compaction happens once only when the estimate crosses the trigger point ([ContextCompressor], the full history untouched), a transient fault of the main model is retried by [retry], and when the context is too long it is compressed harder and sent once more,
 * when lightSteps is on, work is split between the big and small model by [router] (a light model error is not retried, and this step goes straight to the main model). [reset] at the start of each task.
 *
 * Both the main model and the light model may be a model group ([ModelPool]): one call picks one by member capability and policy, and on failure [FailoverPolicy] switches to the next;
 * each member has its own compaction state and usage anchor, and when switching member [viewFor] removes another provider's private data.
 */
internal class ModelCaller(
    private val model: ChatModel,
    private val tools: ToolDispatcher,
    private val router: ModelRouter?,
    private val flags: SpeedFlags,
    private val retry: RetryPolicy,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
    private val autonomous: Boolean = false,
    private val trace: RunTrace? = null,
    /** The main model's fallback (project 3): when the main model fails at this step and [Failover] says switch, they take over in order; none by default, and the behaviour is the same as before. */
    private val fallbacks: List<ChatModel> = emptyList(),
    /** Provider IDs parallel to the main model chain, used to judge whether the daily budget applies to the fallback. */
    private val chainProviderIds: List<String?> = emptyList(),
) {
    /** One compaction state per model: its own context and the history it sent itself, so the light model's compaction does not drag down the main model's request prefix. */
    private val compressors = java.util.IdentityHashMap<ChatModel, ContextCompressor>()
    private fun compressorFor(m: ChatModel) =
        compressors.getOrPut(m) { ContextCompressor(tools.index, structured = flags.structuredCompaction,
            diffScreens = tools.inlineScreen, triggerOverride = m.capabilities.compactionTriggerTokens,
            foldEvery = m.capabilities.compactionEveryRounds) }
    private val compactions = java.util.IdentityHashMap<ChatModel, CompactionState>()
    /** The time already waited for retries in this task (against [RetryPolicy.taskWaitBudgetMs]). */
    private var taskRetryWaitMs = 0L

    /** The main model chain: [model] plus the fallbacks. After switching over, the rest of this task uses it (the same reasoning as disabling the light model), and [reset] goes back to the main model. */
    private val chain: List<ChatModel> = listOf(model) + fallbacks
    private var chainIndex = 0

    /** The main model's original error in this task, and the error each model on the chain made first (used for the wording when the whole chain fails, MK-1 batch 2); cleared by [reset]. */
    private var headError: ModelError? = null
    private val trialLog = ArrayList<Pair<Int, ModelError>>()

    /** The model actually used by the latest main model call: after switching to a fallback it is the fallback; [routed] accounts by it. */
    var lastMainUsed: ChatModel = model
        private set

    /** This task's system prompt: assembled at the start from the same tool list sent to the model ([SystemPrompt.assemble]), unchanged within the task. */
    var systemPrompt: String = ""

    /** Plugin prompt hook: the assembled system prompt passes through it before being sent to the model; sent as it is when null. */
    var promptTransform: (suspend (String) -> String)? = null

    /** The time the latest call spent before the request that succeeded (failed requests, backoff, switching members); counted from the first request really sent. */
    var lastRetryWaitMs = 0L
        private set

    /** Which model gave each reply already in history (by message identity); when switching model it is used to remove another provider's private data. Ones not recorded (already in history before the task started) are treated as given by the main model. */
    private val producers = java.util.IdentityHashMap<Message, ChatModel>()

    /** Replies with real usage (by message identity) and the model that gave them are the anchor for measuring request size ([UsageMeter]); cleared after compaction rewrites the prefix. */
    private val anchors = java.util.IdentityHashMap<Message, Pair<ChatModel, UsageMeter.Anchor>>()
    /** The fixed-overhead estimate of each model's latest request; recorded into the anchor together with the usage when the reply enters history. */
    private val lastOverhead = java.util.IdentityHashMap<ChatModel, Int>()

    fun reset(prompt: String) {
        systemPrompt = prompt
        compactions.clear()
        taskRetryWaitMs = 0
        chainIndex = 0
        headError = null
        trialLog.clear()
        lastMainUsed = model
        compressors.values.forEach { it.forget() }
        producers.clear()
        anchors.clear()
        lastOverhead.clear()
    }

    /** A reply entered history: record which model gave it; one with real usage is recorded as the anchor of the context size. */
    fun noteReply(m: Message, used: ChatModel, usage: Usage?) {
        if (m.role == Role.Assistant) producers[m] = used
        val overhead = lastOverhead[used]
        if (usage != null && overhead != null) anchors[m] = used to UsageMeter.Anchor(usage, overhead)
    }

    /** How big the whole request sent to [using] is: the latest reply it gave with real usage is the anchor, and without one it is a full estimate (see [UsageMeter]). */
    private fun requestTokens(messages: List<Message>, using: ChatModel, overhead: Int, scale: Double): Int =
        UsageMeter.of(messages, overhead, scale) { m -> anchors[m]?.takeIf { it.first === using }?.second }

    /** Whether the split is in effect in this task: the switch is on, the light model can take phone steps, and it was not disabled by an unrecoverable error. */
    private val routing: Boolean get() = flags.lightSteps && router?.active == true

    /** When the split is on, the model and role of each call are recorded in the run record (also after being disabled, for comparison). */
    val recordRoles: Boolean get() = flags.lightSteps && router != null

    fun roleOf(m: ChatModel) = if (router?.isLight(m) == true) ROLE_LIGHT else ROLE_MAIN

    /** Which model group the member used for this call belongs to; null for a single model. A child task without a router falls back to the main pool. */
    fun groupOf(m: ChatModel): String? {
        router?.groupOf(m)?.let { return it }
        val mainPool = model.asPool()
        return if (mainPool === m || mainPool.owns(m)) mainPool.groupName else null
    }

    /**
     * Pick a model by [router]. When the light model errors, calls no tool (a reply with no calls is the final answer, given only by the main model), or wants to give up, confirm, take over, ask or do something irreversible,
     * its reply is not executed (the usage is recorded as [ROLE_LIGHT_REJECTED]), this step asks the main model instead, and before asking again [restarted] reports the new start time.
     * Returns the reply and the model actually used.
     */
    suspend fun routed(
        history: List<Message>, specs: List<ToolSpec>, track: StepTrack, step: Int, restarted: (Long) -> Unit,
        onText: ((String) -> Unit)? = null,
    ): Pair<ModelReply, ChatModel> {
        val r = router?.takeIf { routing } ?: return askRouted(history, specs, step, onText = onText)
        val picked = r.pick(track.context(step, history.any { m -> m.parts.any { it is Part.Image } }).copy(userSpoke = userSpokeSinceReply(history)))
        if (!r.isLight(picked)) return askRouted(history, specs, step, onText = onText)
        // The light model's context may be smaller: whether it reports too long and how much it folded do not drag down the main model (compaction state is kept per model)
        val asked = now()
        val light = try {
            complete(history, specs, picked.asPool(), RetryPolicy.NONE, step, onText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError.TaskBudgetExceeded) {
            // The whole run shares one budget; after a light failure it cannot ask the main model instead.
            throw e
        } catch (e: Exception) {
            // Key, quota, model name or the request itself is wrong and retrying is useless: the rest of this task's steps use the main model
            if (e is ModelError.Auth || e is ModelError.IllegalHeader || e is ModelError.QuotaExceeded || e is ModelError.DailyBudgetExceeded || e is ModelError.ModelNotFound ||
                e is ModelError.ModelNotAvailable || e is ModelError.ToolsUnsupported ||
                e is ModelError.ChatGptLimitReached || e is ModelError.ChatGptNotEligible || e is ModelError.SignInExpired || e is ModelError.AccountPlanNotAllowed ||
                e is ModelError.GroupUnavailable || e is ModelError.GroupExhausted ||
                (e is ModelError.Server && e.status in 400..499)) r.disable()
            null
        }
        val first = light?.first?.parts?.firstActionCall()
        if (light != null && first != null && !needsMain(first)) return light
        r.noteTrouble()
        val reply = light?.first
        val used = light?.second
        val text = reply?.parts?.filterIsInstance<Part.Text>()?.joinToString("") { it.text }?.trim().orEmpty()
        emit(RunEvent.ModelReply(
            now(), step, RunEvent.clip(Redactor.text(text)), first?.name, first?.let { Redactor.args(tools.verb(it.name), it.argsJson, secretField = true) },
            reply?.usage?.inputTokens, reply?.usage?.outputTokens, reply?.usage?.cachedInputTokens, now() - asked,
            used?.name ?: picked.name, ROLE_LIGHT_REJECTED, group = r.groupOf(picked),
        ))
        emit(RunEvent.State(now(), "light_to_main", first?.name ?: if (light == null) "light_error" else "no_tool"))
        onText?.invoke("")
        restarted(now())
        return askRouted(history, specs, step, onText = onText)
    }

    /** After the last model reply there are the user's own words (an interjection, see [Author.User]); the opening sentence comes before the first reply and does not count. */
    private fun userSpokeSinceReply(history: List<Message>): Boolean {
        val last = history.indexOfLast { it.role == Role.Assistant }
        return last >= 0 && (last + 1 until history.size).any { history[it].author == Author.User }
    }

    private fun needsMain(call: Part.ToolCall): Boolean =
        ModelRouter.mainOnly(call.name, tools.verb(call.name)) ||
            (!autonomous && ConfirmDecision.mayBeIrreversible(tools, call.name, parseArgs(call.argsJson)))

    /**
     * Ask [using] (the main model by default): what is sent is a compressed copy of the history made for it ([viewFor]).
     * When asking the main model it goes through the main model chain: if [complete] gives up (retries exhausted or not retryable) and [Failover] says switch, the next one on the chain is asked; when the chain is used up or [Failover] says not to switch,
     * it is thrown as it is, with the failure wording the same as when there is no fallback. Other models are still asked with one shot as before.
     */
    suspend fun ask(history: List<Message>, specs: List<ToolSpec>, step: Int, using: ChatModel = model, onText: ((String) -> Unit)? = null): ModelReply =
        askRouted(history, specs, step, using, onText).first

    /** Same as [ask], returning the model that actually answered (it may be any member in a group). Asking the main model likewise goes through the main model chain. */
    suspend fun askRouted(
        history: List<Message>, specs: List<ToolSpec>, step: Int, using: ChatModel = model, onText: ((String) -> Unit)? = null,
    ): Pair<ModelReply, ChatModel> {
        if (using !== model) return complete(viewFor(history, using), specs, using.asPool(), retry, step, onText)
        // The wording when the whole chain fails (MK-1 batch 2): mainly the main model's original error, with where each fallback went wrong attached (see [terminalError]);
        // if only one model was tried it is handed out as it is, the same as when there is no fallback. Each step first records the error into [trialLog]: after switching over,
        // later steps start by asking the fallback directly and the main model's error is not at hand, so the wording of the whole chain can be put together only from this record.
        while (true) {
            val current = chain[chainIndex]
            try {
                val result = complete(viewFor(history, current), specs, current.asPool(), retry, step, onText)
                lastMainUsed = result.second
                return result
            } catch (e: ModelError) {
                if (trialLog.none { it.first == chainIndex }) trialLog += chainIndex to e
                if (chainIndex == 0 && headError == null) headError = e
                val next = Failover.nextIndex(e, chainIndex, chainProviderIds, chain.size) ?: throw terminalError(e)
                onText?.invoke("")
                emit(RunEvent.State(now(), "model_switch", "${current.name} -> ${chain[next].name} ${RetryPolicy.label(e)}"))
                chainIndex = next
            }
        }
    }

    /** The chain will not switch any more, deciding which error to hand out: a budget error as it is; only one model tried as it is; a whole chain tried is wrapped as [ModelError.ChainFailed]. */
    private fun terminalError(e: ModelError): ModelError {
        // When the current error is itself a budget error it takes precedence; otherwise an earlier budget error on the chain takes precedence over wrapping (review T-1112-74a8f2 D1): a budget error is not wrapped in ChainFailed and is handed out as it is
        if (e is ModelError.TaskBudgetExceeded || e is ModelError.DailyBudgetExceeded) return e
        trialLog.map { it.second }.firstOrNull {
            it is ModelError.TaskBudgetExceeded || it is ModelError.DailyBudgetExceeded
        }?.let { return it }
        return if (trialLog.size < 2) e
        else ModelError.ChainFailed(headError ?: e, trialLog.map { (index, err) -> chain[index].name to err })
    }

    /**
     * The history sent to [to]: replies not given by [to] have the thinking content and the private data on calls removed (these can only be returned as they are to the model that produced them).
     * A reply with no recorded source is treated as given by the main model: kept when sent to the main model (or a group containing it), and stripped when sent to a light model or a fallback. It looks only at whether fields exist, regardless of provider.
     */
    private fun viewFor(history: List<Message>, to: ChatModel): List<Message> {
        if (producers.isEmpty() && to === model) return history
        return history.map { m ->
            val from = producers[m]
            val foreign = m.role == Role.Assistant && (from?.let { !belongsTo(to, it) } ?: !belongsTo(to, model))
            if (!foreign || m.parts.none { it is Part.Thinking || (it is Part.ToolCall && it.opaque != null) }) m
            else m.copy(parts = m.parts.mapNotNull { p ->
                when {
                    p is Part.Thinking -> null
                    p is Part.ToolCall && p.opaque != null -> p.copy(opaque = null)
                    else -> p
                }
            })
        }
    }

    /** Whether [from] is a member of the pool [to]; for a single model it is the same object. */
    private fun belongsTo(to: ChatModel, from: ChatModel): Boolean =
        (to as? ModelPool)?.owns(from) ?: (to === from)

    /** The moment the first request is really sent within one call; kept after switching member, and the waiting time is counted from it. */
    private class AttemptClock { var firstAttemptAt: Long? = null }

    /**
     * One call: order the members by policy and try one by one; on success return the reply and the model actually used.
     * When a group has several candidates the same member is retried at most once, leaving the chance to the next one; a single model keeps the original retry count.
     */
    private suspend fun complete(
        history: List<Message>, specs: List<ToolSpec>, pool: ModelPool, policy: RetryPolicy, step: Int,
        onText: ((String) -> Unit)? = null,
    ): Pair<ModelReply, ChatModel> {
        lastRetryWaitMs = 0
        // A single-model pool does not look at selection conditions: there is no need to estimate the whole history for it (very expensive in a long conversation)
        val candidates = if (pool is SingleMemberPool) pool.members else pool.ordered(needOf(history, specs))
        if (candidates.isEmpty()) throw ModelError.GroupUnavailable(pool.groupName ?: "", "no usable member")
        val clock = AttemptClock()
        var last: Throwable? = null
        for ((index, member) in candidates.withIndex()) {
            val using = member.model
            val memberBegan = now()
            try {
                val reply = attemptMember(
                    viewFor(history, using), specs, using, policy, step, onText, clock,
                    maxRetries = if (candidates.size > 1) minOf(policy.maxRetries, 1) else policy.maxRetries,
                )
                pool.noteResult(member, now() - memberBegan, null)
                return reply to using
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelError) {
                last = e
                pool.noteResult(member, now() - memberBegan, e)
                if (!FailoverPolicy.canFailover(e) || index == candidates.lastIndex) throw e
                onText?.invoke("")
                val next = candidates.getOrNull(index + 1)
                emit(RunEvent.State(
                    now(), "model_route",
                    "${pool.groupName ?: "group"} ${member.label} -> ${next?.label ?: "-"} ${RetryPolicy.label(e)}",
                ))
            } catch (e: Exception) {
                last = e
                pool.noteResult(member, now() - memberBegan, e)
                if (index == candidates.lastIndex) throw e
                onText?.invoke("")
            }
        }
        throw last ?: ModelError.GroupUnavailable(pool.groupName ?: "")
    }

    /** One full attempt on [using]: compaction, sending the request, same-member retry, and recompression on too-long. */
    private suspend fun attemptMember(
        history: List<Message>, specs: List<ToolSpec>, using: ChatModel, policy: RetryPolicy, step: Int,
        onText: ((String) -> Unit)?, clock: AttemptClock, maxRetries: Int,
    ): ModelReply {
        var retries = 0
        val overhead = TokenEstimate.of(systemPrompt) + specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
        val contextTokens = using.capabilities.contextTokens
        val compressor = compressorFor(using)
        var compaction = compactions[using] ?: CompactionState()
        var overflowRetried = false
        var overflowRewrote = false
        while (true) {
            val current = ContextRecovery.ensure(history, compressor.current(history, contextTokens))
            val currentTokens = requestTokens(current, using, overhead, compressor.scale)
            val raw = compressor.compress(history, contextTokens, currentTokens, compaction.aggressive, overhead, using.capabilities.maxImages)
            if (raw.rewritten) anchors.clear()
            val restored = ContextRecovery.ensure(history, raw.messages)
            val sent = if (restored === raw.messages) raw else raw.copy(messages = restored, estimate = TokenEstimate.of(restored))
            val (next, report) = CompactionPolicy.sent(compaction, sent.foldedSteps)
            if (report) emit(RunEvent.Compressed(now(), sent.foldedSteps))
            compaction = next
            compactions[using] = compaction
            try {
                // When a diff's base was clipped or folded, the next write action sends the full list
                if (tools.inlineScreen) tools.setVisibleObservations(visibleReads(sent.messages))
                // If a 429 was hit, wait for the global cooldown window to pass before sending (when not cooling down it returns at once, zero overhead)
                RateLimitGovernor.awaitClear(using.name)
                // Counted from the first request sent: failed requests, backoff and switching member all count as retry waiting, and preparation before the first send does not
                val sentAt = now()
                lastRetryWaitMs = clock.firstAttemptAt?.let { sentAt - it } ?: 0L
                if (clock.firstAttemptAt == null) clock.firstAttemptAt = sentAt
                suspend fun invokeModel(): ModelReply {
                    val prompt = promptTransform?.invoke(systemPrompt) ?: systemPrompt
                    return if (onText == null) using.complete(prompt, sent.messages, specs)
                    else if (using is StreamingChatModel) using.completeStreaming(prompt, sent.messages, specs, onText)
                    else using.complete(prompt, sent.messages, specs).also { result ->
                        result.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                            .takeIf(String::isNotEmpty)?.let(onText)
                    }
                }
                suspend fun send(): ModelReply =
                    if (currentCoroutineContext()[ConversationMeter] != null && roleOf(using) == ROLE_MAIN)
                        withContext(ConversationMeter.MainRequest(step)) { invokeModel() }
                    else invokeModel()
                val reply = if (trace == null) send() else {
                    val change = when {
                        overflowRewrote -> "overflow_compaction folded=" + raw.foldedSteps
                        raw.rewritten && current != sent.messages -> "history_rewritten folded=" + raw.foldedSteps
                        else -> null
                    }
                    overflowRewrote = false
                    trace.modelCall(step, using, tools::verb, change, sent.messages) { send() }
                }
                return reply.also { r ->
                    RateLimitGovernor.reportSuccess(using.name)
                    lastOverhead[using] = overhead
                    r.usage?.let { compressor.calibrate(sent.estimate + overhead, it.inputTokens) }
                }
            } catch (e: ModelError.ContextTooLong) {
                onText?.invoke("")
                val (after, again) = CompactionPolicy.overflow(compaction, overflowRetried) {
                    compressor.overflow(history, contextTokens, overhead)
                }
                compaction = after
                compactions[using] = compaction
                overflowRetried = true
                if (again) { anchors.clear(); overflowRewrote = true }
                if (!again) throw e
            } catch (e: ModelError) {
                onText?.invoke("")
                if (e is ModelError.RateLimited) {
                    // 429: record into the global cooldown window, and other tasks/sub-agents wait too; with no retry quota left, hand it to chain switching at once.
                    val wait = RateLimitGovernor.reportRateLimited(using.name, e.retryAfterMs)
                    val hasFallback = chainIndex + 1 < chain.size && chain[chainIndex] === using
                    val withinRetryLimit = retries < maxRetries &&
                        (!hasFallback || retries < RATE_LIMIT_FAILOVER_RETRIES)
                    val withinWaitLimit = !hasFallback || wait <= RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS
                    if (!withinRetryLimit || !withinWaitLimit || taskRetryWaitMs + wait > policy.taskWaitBudgetMs) throw e
                    retries += 1
                    taskRetryWaitMs += wait
                    emit(RunEvent.State(now(), "model_retry", "${roleOf(using)} rate_limited #$retries ${wait}ms"))
                    continue
                }
                val wait = policy.delayFor(e, retries, taskRetryWaitMs, maxRetries) ?: throw e
                retries += 1
                taskRetryWaitMs += wait
                emit(RunEvent.State(now(), "model_retry", "${roleOf(using)} ${RetryPolicy.label(e)} #$retries ${wait}ms"))
                // Cancelling the task while waiting ends it there
                delay(wait)
            }
        }
    }

    /** What this request needs from a member: whether tools are needed, whether there are images, and how big the estimate is. */
    private fun needOf(history: List<Message>, specs: List<ToolSpec>): ModelNeed {
        val images = history.sumOf { m -> m.parts.count { it is Part.Image } }
        val overhead = TokenEstimate.of(systemPrompt) + specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
        return ModelNeed(
            toolCalls = specs.isNotEmpty(), vision = images > 0, images = images,
            estimatedTokens = TokenEstimate.of(history) + overhead,
        )
    }

    companion object {
        /** The value of [RunEvent.ModelReply.role]; null when the split is not in effect. */
        const val ROLE_MAIN = "main"
        const val ROLE_LIGHT = "light"
        /** The light model's reply was not executed and this step asked the main model instead; it is still one model call, and the usage is still recorded. */
        const val ROLE_LIGHT_REJECTED = "light_rejected"
        /** With a fallback, the current main model gets only one 429 retry chance, to avoid using up the task budget in a single model's cooldown. */
        private const val RATE_LIMIT_FAILOVER_RETRIES = 1
        /** With a fallback, if this Retry-After is exceeded it switches to the fallback directly. */
        private const val RATE_LIMIT_FAILOVER_WAIT_BUDGET_MS = 5_000L
    }
}

/** The reads still fully visible in the history sent (by id): read results with an element list and action results with a screen object. */
internal fun visibleReads(messages: List<Message>): Set<String> {
    val out = HashSet<String>()
    for (m in messages) for (p in m.parts) {
        if (p !is Part.ToolResult) continue
        val obj = try { Json.parseToJsonElement(p.content) as? JsonObject } catch (e: SerializationException) { null } ?: continue
        val shown = (obj["screen"] as? JsonObject) ?: obj.takeIf(ScreenElementTable::hasRows) ?: continue
        (shown["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let(out::add)
    }
    return out
}
