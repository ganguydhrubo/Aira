package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.run.trace.RunTrace
import com.ganguydhrubo.aira.core.safety.guard.OperationGuards
import com.ganguydhrubo.aira.core.safety.guard.GuardVerdict
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.screen.observation.tag
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.prompt.PromptVersion
import com.ganguydhrubo.aira.core.tool.parseArgs
import com.ganguydhrubo.aira.core.action.ActionExecutor
import com.ganguydhrubo.aira.core.action.ActionOutcome
import com.ganguydhrubo.aira.core.action.ActionRecorder
import com.ganguydhrubo.aira.core.action.OutwardPacing
import com.ganguydhrubo.aira.core.action.ApprovalSettings
import com.ganguydhrubo.aira.core.action.ConfirmChoice
import com.ganguydhrubo.aira.core.action.FollowUp
import com.ganguydhrubo.aira.core.action.Origin
import com.ganguydhrubo.aira.core.action.Presented
import com.ganguydhrubo.aira.core.action.Refusals
import com.ganguydhrubo.aira.core.device.access.AppAccessDenied
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationGate
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.learn.knowledge.ChannelFacts
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.memory.ProfileEntry
import com.ganguydhrubo.aira.core.learn.memory.MemoryStore
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.proactive.ObservedContext
import com.ganguydhrubo.aira.core.run.record.Redactor
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.run.RunEventBus
import com.ganguydhrubo.aira.core.run.RunInbox
import com.ganguydhrubo.aira.core.run.RunSpec
import com.ganguydhrubo.aira.core.run.RunProvenance
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.run.Interaction
import com.ganguydhrubo.aira.core.run.LocalInteraction
import com.ganguydhrubo.aira.core.run.Delivery
import com.ganguydhrubo.aira.core.model.usage.RunUsageTally
import com.ganguydhrubo.aira.core.tool.HandBack
import com.ganguydhrubo.aira.core.tool.HandBackOutcome
import com.ganguydhrubo.aira.core.tool.Outcome
import com.ganguydhrubo.aira.core.tool.AskPort
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.learn.replay.RouteMatcher
import com.ganguydhrubo.aira.core.screen.map.ScreenMapStore
import com.ganguydhrubo.aira.core.safety.verify.Verifier
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.time.ZoneId
import com.ganguydhrubo.aira.core.screen.user.UserScreenSource

/** A look taken after a batch is done: content and picture from the same moment. */
internal fun batchViewNote(content: String) = Feedback.format("batch_view_note", "screen" to content)

/** After the progress block is taken out, the rest of the text stays one assistant message; the calls and their private data are kept as they are. */
internal fun cleanReplyParts(parts: List<Part>, text: String): List<Part> {
    var textWritten = false
    return parts.mapNotNull { part ->
        if (part !is Part.Text) part else if (textWritten) null else {
            textWritten = true
            Part.Text(text).takeIf { text.isNotEmpty() }
        }
    }
}

/**
 * Writing or editing Aira's own memory does not first ask "is this discussion or an action". That judgement decides whether to read or touch Apps and websites; these two tools touch only Aira's own memory,
 * and each has its own validation (the quote must come from this turn's words of the user, and editing or deleting also needs the words to say so explicitly, see MemoryTools), and a change can be undone on the result card.
 * When it was left to that judgement, requests like "summarise this and save it to memory" or "make those entries shorter" were judged as discussion on a real device: the call was dropped and the model was asked again without tools,
 * so the model had to write the call out as text, and the task ended with "tool call not recognised".
 * Something like "if I asked you to delete that one, what would you do" that is only a question is refused by memory_edit itself (see onlyAsking in MemoryEdit).
 */
private val MEMORY_WRITE_VERBS = setOf(Verb.MemorySave, Verb.MemoryEdit)
private val MEMORY_VERBS = setOf(Verb.MemorySearch, Verb.MemorySave, Verb.MemoryEdit)
/** While discussing history, local memory and skill material and the records of earlier turns can still be looked up; these calls do not open Apps or websites. */
private val DISCUSSION_LOOKUP_VERBS = setOf(Verb.MemorySearch, Verb.KnowledgeSearch, Verb.KnowledgeRead, Verb.SkillSearch, Verb.SkillRead, Verb.HistoryRead, Verb.NoticesRead)

/**
 * Drives the "model <-> tool" loop and does only scheduling: ask the model ([ModelCaller]) -> hand to the execution entry ([ActionExecutor]) ->
 * decide reminders, advice and the outcome by policy ([TurnPolicy], [StopRules], [StuckAdvice], [NoticePolicy]) -> write into history.
 * Outcome: a reply with no tool call is the final answer for the user (checked by [AnswerReview], with the sources found by code from the evidence ledger);
 * the text written with a call is the progress note ([TaskState.Running.narration]). Cannot be done, needs to ask the user, or needs the user to do it by hand go through end_not_done,
 * ask_user and hand_to_user. Only an empty reply (or one cut off by the output limit) is reminded, and only once.
 * Each round executes only the first tool call; before a write action it passes [gate] (suspends when a capability's precondition is not met, such as the phone being locked), and the guard verdict goes into the guard field of the tool result.
 * Before the gate suspends it reports the reason with setWaiting (the [TaskState.Held] the capability gave) and passes null when let through;
 * during the wait that state is shown externally, and Running resumes afterwards.
 * The run is handed to [sink] as [RunEvent]s (redacted, large fields shortened), and saved pictures are handed out through [RunSink.media].
 */
class AgentLoop(
    internal val model: ChatModel,
    internal val tools: ToolDispatcher,
    internal val basePrompt: String,
    internal val maxSteps: Int = DEFAULT_MAX_STEPS,
    internal val gate: suspend (setWaiting: (TaskState?) -> Unit) -> Unit = {},
    internal val knowledge: KnowledgeStore? = null,
    /** Screen maps (page structure) of each App; not injected when null. Given together with APP.md when entering an App that has one. */
    internal val screenMaps: ScreenMapStore? = null,
    sink: RunSink = RunSink.NONE,
    /** Installed Apps (package name, display name), used only to pick reference material by the task text; treated as an empty list when unavailable. */
    internal val installedApps: suspend () -> List<Pair<String, String>> = { emptyList() },
    /** An independent check requested by risk before the final answer is handed over (see [AnswerReview]); when null only the literal check is done (the product path must give it). */
    internal val verifier: Verifier? = null,
    /** The confirmation gate for payments; the autonomous path passes null and does not offer request_confirmation to the model. */
    internal val confirmations: ConfirmationGate? = ConfirmationGate(),
    /** Ask / autonomous (when switched to autonomous midway it follows from the next step); default ask. */
    internal val approvals: ApprovalSettings = ApprovalSettings.ASK,
    /** Time limit for waiting for the user's confirmation; on timeout it counts as not consented; when null it waits forever (tests). */
    confirmTimeoutMs: Long? = null,
    /** Aira's own package name: write actions on it are not done. */
    internal val selfPackage: String? = null,
    /** Time limit for waiting for the user to answer a follow-up (ask_user and the ambiguity question before starting); timing uses the coroutine dispatcher's clock, and virtual time in tests. */
    inputTimeoutMs: Long = DEFAULT_INPUT_TIMEOUT_MS,
    /** Facts used for choosing a channel; when given, a line "available channels" is injected at the start of the task. */
    internal val channelFacts: (suspend () -> ChannelFacts)? = null,
    /** Speed switches; all off by default. */
    val flags: SpeedFlags = SpeedFlags.OFF,
    /** The clock used for event times and durations; replaced by a fake clock in tests. */
    internal val clock: () -> Long = System::currentTimeMillis,
    /** The big/small model split; used only when flags.lightSteps is on. */
    router: ModelRouter? = null,
    /** An independent intent judgement the first time a UI conversation wants to use tools; null keeps the original behaviour of evaluation and other entry points. */
    internal val intentJudge: ChatModel? = null,
    /** An optional typed intent judgement; when unsure or failed it still asks intentJudge, and it does not replace the main model and the execution gate. */
    intentDecision: com.ganguydhrubo.aira.core.model.decision.DecisionModel? = null,
    /** Route matching for experience replay; used only when flags.replay is on. */
    routes: RouteMatcher? = null,
    /** The skill catalogue (including personal skills); at task start all skills are listed, and a few App/site knowledge index entries are given by the goal. When null or [recommendSkills] is off no index is given. */
    internal val skills: GuideCatalog? = null,
    internal val recommendSkills: Boolean = true,
    /** Memory; when null (or the master switch is off) nothing is retrieved or injected and the memory_* tools are not offered. */
    internal val memory: MemoryStore? = null,
    /** The local time in the runtime state is written in this time zone. */
    internal val zone: ZoneId = ZoneId.systemDefault(),
    /** Retry when a model call meets a transient fault (rate limit, 5xx, network). */
    retry: RetryPolicy = RetryPolicy(),
    /** Asked once before a reply with no calls is accepted as the final answer (see [BeforeAccept]); by default accepted as is. Not asked in the last round after steps run out. */
    internal val beforeAccept: suspend (answer: String) -> BeforeAccept = { BeforeAccept.Accept },
    internal val interaction: Interaction = LocalInteraction,
    internal val profileSnapshot: List<ProfileEntry> = emptyList(),
    internal val autonomous: Boolean = false,
    /** The part proactive capabilities collected from notifications and that is good enough to bring into this task (see [com.ganguydhrubo.aira.core.proactive.ObservedContext]); null if none. */
    internal val observed: String? = null,
    /** The supplementary note attached when the front desk dispatches a job (background and tidy-up); it enters the context as Aira's note, not the user's original words ([utterances]). null if none. */
    internal val deskNote: String? = null,
    /** The interactive UI turns on a visible text stream; evaluation and background calls keep the original request format. */
    internal val streamReplies: Boolean = false,
    /** The screen the user sent in this conversation (see [UserScreenTurns]); when none, the line with the screen is given to the model as it is. */
    internal val userScreens: UserScreenSource? = null,
    /** Evaluation may keep the old closing check; for the interactive product the execution process observes results and the closing only tidies the sources. */
    internal val reviewFinalAnswer: Boolean = true,
    /** Gap between two outward actions (send, submit) in a row in the same site or App; by default no waiting. */
    internal val outwardPacing: OutwardPacing = OutwardPacing.Off,
    /** The main model's fallback chain; [modelChainProviderIds] runs parallel to the main model and fallback models. */
    internal val modelFallbacks: List<ChatModel> = emptyList(),
    internal val modelChainProviderIds: List<String?> = emptyList(),
    internal val trace: RunTrace? = null,
    /** Plugin prompt hook: the assembled system prompt passes through it before being sent to the model; sent as it is when null. */
    internal val promptTransform: (suspend (String) -> String)? = null,
    /** The persona used this round (name . revision number); written only into the run record, and does not take part in prompt assembly. null if no persona. */
    internal val personaLabel: String? = null,
    internal val stages: TaskStages? = null,
) {
    init {
        require(maxSteps > 0) { "maxSteps must be positive" }
        // Only when replay is on is the target element and anchors fetched before a write action
        tools.captureTargets = flags.replay
        tools.observeMcpCalls(::showMcpCall)
    }

    /** The run record: written in causal order (see [RecordOrder]). */
    val events = RunEventBus().also { bus ->
        bus.subscribe(sink)
        trace?.let { bus.subscribe(it) }
    }
    internal val sink = RecordOrder(events).also { order ->
        // Every observation recorded into the evidence ledger goes into the run record as it is (following the result of the call that read it)
        tools.observer = { record { order.observed(RunEvent.Observed.of(it)) } }
    }

    internal val caller = ModelCaller(model, tools, router, flags, retry, ::emit, ::now, autonomous, trace, modelFallbacks, modelChainProviderIds)
    internal val intentGate = intentJudge?.let {
        IntentGate(it, model.takeUnless { main -> main === it }, intentDecision) { detail ->
            emit(RunEvent.State(now(), "jev_intent", detail))
        }
    }
    internal val routeMatcher = routes
    /** This task's context generator (shell, budget, reference material already given). */
    internal var ctx = ContextBuilder()
    /** The screen the user sent in this task (built at the start). */
    internal var screens: UserScreenTurns? = null
    /** How this turn's original words look to the model (replaced by a note when a screen is carried, see [UserScreenTurns]); null before the start. The outcome judgement and memory extraction read by it. */
    @Volatile var taskText: String? = null
        internal set
    /**
     * The words the user typed this time in the latest utterance (the opening words or an interjection), see [ownWords]; when an interjection has no typed words (only a screen sent, only text selected) the previous one's are kept.
     * The language hint and the answer's language check go by it; the quotes for memory and skills take [UserWords.said] (which also accepts what he quoted of what he said himself).
     */
    internal var latestWords = ""

    internal val _state = MutableStateFlow<TaskState>(TaskState.Idle)
    val state: StateFlow<TaskState> = _state.asStateFlow()

    @Volatile internal var usedMemory: List<String> = emptyList()
    /** The ids of entries listed in this task's memory block; read after the task ends. */
    val usedMemoryIds: List<String> get() = usedMemory

    /** Whether this task carried the part "obtained from notifications" at the start; read after the task ends (if carried, memories are not extracted automatically, which is known without reading the run record). */
    val carriedObserved: Boolean get() = observed != null

    /** The capability groups really used in this task (recorded into this round so the next round expands them in advance at the start); read after the task ends. */
    val usedGroups: Set<String> get() = tools.used

    /** What the user said this time (for checking the quotes of memory_save and skill_save); collected when given, only in memory, and cleared at the start of each task. */
    internal val utterances get() = tools.utterances

    internal val user = UserExchange(tools, confirmations, confirmTimeoutMs, inputTimeoutMs, { utterances }, { _state.value = it }, ::emit, ::now)
    /** The consent for its own tool this time: reuses the path that waits for the user's answer, waiting within the same tool call and not split into two steps. */
    internal val askPort = object : AskPort {
        override suspend fun awaitAnswer(prompt: String, options: List<String>?) = user.awaitAnswer(prompt, options)
    }
    init { tools.ctx.ask = askPort }
    internal val replay = routes?.let { RouteReplay(it, tools, ::awaitGate, { r -> gateState = r; _state.value = r }, ::emit, clock) }

    @Volatile internal var job: Job? = null
    /** The UI state restored after the lock-screen / taken-away gate finishes waiting (the current step, batch or replay). */
    @Volatile internal var gateState: TaskState = TaskState.Idle
    @Volatile internal var cancelRequested = false
    /** The step whose request was cancelled by an interjection; streamed text arriving late afterwards is no longer shown. */
    @Volatile internal var interruptedStep = 0
    /** What the user said in earlier turns of this conversation, only for the checker to understand follow-ups; it holds nothing from the working model. */
    internal var earlierGoals: List<String> = emptyList()
    /** The outcome of this run; used by the route count after the outcome has been judged ([noteOutcome]). */
    @Volatile internal var lastEnd: TaskState? = null
    internal val review = AnswerReview(tools, verifier, ::emit, ::now)
    /** The screen picture id saved at each step of this task (step -> id), by which the answer's sources attach pictures. */
    internal val media = mutableMapOf<Int, MutableList<Int>>()
    /** This task's answer was already sent back once because the check did not match; if it still does not match it is handed over marked unconfirmed and not sent back again. */
    internal var gapsNudged = false
    internal var provenance = RunProvenance()
    val activeAsk: Delivery.Ask? get() = user.activeAsk

    /** New entry: interjections and control in the same conversation enter through [inbox]; the old entry keeps using the same execution path. */
    suspend fun run(spec: RunSpec, inbox: RunInbox): TaskState {
        suspend fun start() = runInternal(spec.goal, spec.priorTurns, inbox, spec.provenance, spec.threadId, spec.tokenBudget)
        // The App installs a shared tally around the whole run, and child tasks use it too; when going straight through the core entry, this is where the RunSpec's budget is made to take effect.
        if (spec.tokenBudget == null || currentCoroutineContext()[RunUsageTally] != null) return start()
        return withContext(RunUsageTally(spec.tokenBudget)) { start() }
    }

    suspend fun run(task: String, priorTurns: List<Turn> = emptyList()): TaskState =
        runInternal(task, priorTurns, null, RunProvenance(), "local")

    internal suspend fun runInternal(
        task: String, priorTurns: List<Turn>, inbox: RunInbox?, runProvenance: RunProvenance, threadId: String,
        tokenBudget: Long? = null,
    ): TaskState {
        cancelRequested = false
        provenance = runProvenance
        user.begin(threadId, runProvenance, interaction)
        inbox?.bind(object : RunInbox.Handler {
            override suspend fun answer(text: String, askId: String?) = user.answerInput(text, askId)
            override suspend fun confirm(choice: ConfirmChoice, askId: String?) = user.answerConfirmation(choice, askId)
            override suspend fun handBack(result: HandBack, askId: String?) = user.resumeAfterTakeover(result, askId)
            override fun cancel() = this@AgentLoop.cancel()
        })
        caller.reset(basePrompt)
        caller.promptTransform = promptTransform
        // Consent is valid only within one task
        confirmations?.reset()
        utterances?.clear()
        emit(RunEvent.TaskStarted(now(), Redactor.text(task), model.name,
            origin = runProvenance.origin.takeIf { it != RunOrigin.Ui }?.name?.lowercase(),
            stepLimit = maxSteps.takeIf { it != Int.MAX_VALUE }, tokenBudget = tokenBudget))
        // The persona is recorded after TaskStarted, and the timeline reads it as "who was used at the start"; nothing is written when there is no persona
        personaLabel?.let { emit(RunEvent.State(now(), "persona", it)) }
        var end: TaskState? = null
        replay?.reset()
        lastEnd = null
        try {
            end = runLoop(task, priorTurns, inbox)
            lastEnd = end
            return end
        } catch (e: CancellationException) {
            end = TaskState.Cancelled
            throw e
        } finally {
            emit(ended(end))
            inbox?.close()
        }
    }

    internal suspend fun runLoop(task: String, priorTurns: List<Turn>, inbox: RunInbox?): TaskState {
        val end = try {
            coroutineScope {
                // The interjection signal is installed in the whole run's context: waits that lose nothing when cancelled end early on it (see waitOrSteer)
                val body = async(inbox?.signal ?: EmptyCoroutineContext) { loop(task, priorTurns, inbox) }
                job = body
                if (cancelRequested) body.cancel()
                body.await()
            }
        } catch (e: CancellationException) {
            if (!cancelRequested) throw e
            TaskState.Cancelled
        } finally {
            job = null
            user.clear()
            confirmations?.reset()
        }
        _state.value = end
        return end
    }

    /** Before a write action it passes [gate]: while suspended the reason for waiting is shown externally, and afterwards [gateState] is restored. */
    internal suspend fun awaitGate() {
        try {
            gate { waiting ->
                _state.value = waiting ?: gateState
                if (waiting != null) emit(waitingEvent(waiting))
            }
        } finally {
            _state.value = gateState
        }
    }

    /**
     * Called after the handed-over answer has had its outcome judged ([OutcomeJudge]): a route that replay ran to the end records one success only when it got done ([LearnGate]).
     * Failed and cancelled tasks are neither judged nor need calling; if not called, no success is recorded.
     */
    suspend fun noteOutcome(outcome: RunOutcome) {
        val end = lastEnd ?: return
        replay?.noteResult(end, outcome)
    }

    /** Hand back the outcome of a takeover; the outcome is handed to the model as the tool result of hand_to_user. */
    suspend fun resumeAfterTakeover(result: HandBack) = user.resumeAfterTakeover(result)

    /** The old way of handing back: always counts as complete; when [note] is [USER_FINISHED_NOTE] it means the user said they finished it themselves. */
    suspend fun resumeAfterTakeover(note: String) =
        resumeAfterTakeover(HandBack(HandBackOutcome.complete, userFinished = note == USER_FINISHED_NOTE))

    /** Answer a follow-up; returns false when no question is waiting (already timed out or answered), and the UI tells the user the answer came late. */
    suspend fun answerInput(text: String): Boolean = user.answerInput(text)

    fun cancelInput(askId: String): Boolean = user.cancelInput(askId)

    suspend fun answerConfirmation(approved: Boolean) = answerConfirmation(if (approved) ConfirmChoice.Once else ConfirmChoice.Deny)

    suspend fun answerConfirmation(choice: ConfirmChoice) = user.answerConfirmation(choice)

    fun cancel() {
        cancelRequested = true
        job?.cancel()
    }

    internal data class LoopOpening(
        val task: String,
        val priorTurns: List<Turn>,
        val screen: UserScreenTurns.Rendered?,
        val context: Message?,
        val memoryMessage: String?,
    )

    internal data class LoopHistory(val messages: MutableList<Message>, val labels: Map<String, String>)

    /** The tool list now given to the model and its system prompt: replaced together when a new group is expanded, and not one character different when none is expanded. */
    internal inner class ToolOffer {
        private var openGroups = tools.expanded
        private val extra = listOfNotNull(BatchRunner.spec(tools.batchable()).takeIf { flags.batchSteps })
        var current = emptyList<ToolSpec>()
            internal set

        private fun keep(spec: ToolSpec): Boolean {
            val verb = tools.verb(spec.name)
            return (confirmations != null || verb != Verb.RequestConfirmation) && (memory != null || verb !in MEMORY_VERBS)
        }

        fun recordPromptVersion(): List<String> {
            // The prompt version is computed as if every group were expanded: the same prompt version does not differ by which groups were expanded this time
            val everything = tools.offeredNow(extra, all = true).filter(::keep)
            emit(RunEvent.PromptVersion(now(), PromptVersion.of(SystemPrompt.assemble(basePrompt, tools.promptSections(everything, all = true)), everything)))
            return everything.map { it.name }
        }

        // Before each model call: when a new group was expanded the tools and system prompt change with it; when not, not one character differs
        fun refresh() {
            val offer = tools.offeredNow(extra).filter(::keep)
            if (offer == current) return
            current = offer
            caller.systemPrompt = SystemPrompt.assemble(basePrompt, tools.promptSections(current))
            (tools.expanded - openGroups).forEach { emit(RunEvent.State(now(), "tools_opened", it)) }
            openGroups = tools.expanded
        }
    }

    internal suspend fun loop(raw: String, rawPrior: List<Turn>, inbox: RunInbox?): TaskState {
        val opening = prepareOpening(raw, rawPrior)
        val task = opening.task
        // Pre-expand at the start: the groups used in the previous round, and those this request will certainly need (see ToolDispatcher.preload)
        tools.preload(task, opening.priorTurns.lastOrNull()?.groups.orEmpty()).forEach { emit(RunEvent.State(now(), "tools_preloaded", it)) }
        val offer = ToolOffer()
        val allToolNames = offer.recordPromptVersion()
        offer.refresh()
        val guards = OperationGuards(maxSteps)
        val recorder = ActionRecorder(sink, clock, saveScreen = { id, png -> sink.media(id, png) })
        val executor = ActionExecutor(tools, guards, confirmations, gate = ::awaitGate, recorder = recorder, offScreen = tools.offScreenGuard(), approvals = approvals,
            provenance = provenance,
            selfPackage = selfPackage, autonomous = autonomous, pacing = outwardPacing, onScreenAction = stages?.let { it::action })
        media.clear()
        gapsNudged = false
        interruptedStep = 0
        // All context other than the user's original words is generated through it: one shell, one budget
        ctx = ContextBuilder(zone = zone)
        val (history, labels) = prepareHistory(opening)
        return LoopSession(opening, offer, allToolNames, guards, recorder, executor, history, labels, inbox).run()
    }

    /** State shared by the model rounds and tool execution in one run; each suspended phase manages its own temporaries. */
    internal inner class LoopSession(
        private val opening: LoopOpening,
        private val offer: ToolOffer,
        private val allToolNames: List<String>,
        private val guards: OperationGuards,
        private val recorder: ActionRecorder,
        private val executor: ActionExecutor,
        private val history: MutableList<Message>,
        private val labels: Map<String, String>,
        private val inbox: RunInbox?,
    ) {
        private val task = opening.task
        private var note = ""
        private var emptyNudged = false
        private var progressOnlyTurns = 0
        // Only after calling tools is there material to check; handing to the user for a payment is like letting an outward action through, and the answer needs a separate check
        private var acted = false
        private var paymentHandedOver = false
        // The user answered a follow-up and nothing else was done yet: the answer is due now, so remind once to do as told (see [owedFollowUp])
        private var answered: String? = null
        private var followUpNudged = false
        private var resultReadNudged = false
        private var languageNudged = false
        // A reply whose tool call leaked into text was just sent back once (see [LeakedToolCall]); recounted once tools are called normally
        private var leakNudged = false
        private fun facts() = ReviewFacts(acted, paymentHandedOver || recorder.outwardActs > 0, recorder.lastChangeMark?.let { !tools.readSince(it) } == true)
        // Each site on the web gets knowledge looked up by domain only the first time it is entered
        private val visitedSites = mutableSetOf<String>()

        // Where the task is now (App, site...); given by the capability side from the result of each call
        private var place: Place? = null
        private var stuck = StuckState()
        private var lastProgressVersion = guards.progressVersion
        private fun stuckAdvice(verdicts: List<GuardVerdict>, typed: String?): String? {
            val version = guards.progressVersion
            val (next, advice) = StuckAdvice.next(stuck, StuckInput(verdicts, typed, place?.name, version != lastProgressVersion))
            lastProgressVersion = version
            stuck = next
            return advice
        }
        private val track = StepTrack()
        private val eachLoop = EachLoopDetector()
        private val progress = TaskProgressTracker(::now, ::emit)
        private var firstToolStep: Int? = null
        private val newData = NewDataTracker()
        private var intent: IntentGate.Intent? = null
        private var intentAssessed = false
        // Judged only once per run; when it cannot be judged (the call failed, the reply is not one of the three words) it is null and goes by the main model's own decision
        private suspend fun assessIntent(): IntentGate.Intent? {
            intentAssessed = true
            // Only a screen sent, nothing said: there are no words to judge, so it is handed to the main model by the rule for guessing intent from a screen
            val result = if (opening.screen != null && opening.screen.words.isEmpty()) null else intentGate?.assess(task, opening.priorTurns)
            emit(RunEvent.State(now(), "intent_gate", result?.name ?: "unavailable"))
            return result
        }
        private fun acceptProgress(parsed: CompletionPlanBlock.Extracted, step: Int) = progress.acceptParsed(parsed, step)

        suspend fun run(): TaskState {
            replayOpening()
            for (step in 1..maxSteps) {
                val end = runStep(step)
                if (end != null) return end
            }
            appendSteers(history, inbox)
            offer.refresh()
            return finalTurn(task, history, offer.current, maxSteps + 1, labels, place, recorder, facts(), inbox, progress)
        }

        private suspend fun replayOpening() {
            // Before the first model call: if there is a suitable route do it first without calling the model; when done or not matching, hand back to the model
            // Routes are recorded and used only for phone ways of doing things: a task that names the web is not replayed
            if (flags.replay && replay != null && !task.trimStart().startsWith(WEB_CHANNEL_PREFIX, ignoreCase = true)) {
                val reviewRoute = provenance.origin == RunOrigin.Ui && intentGate != null && routeMatcher?.candidates(task)?.isNotEmpty() == true
                if (reviewRoute) intent = assessIntent()
                if (!reviewRoute || intent == IntentGate.Intent.Read || intent == IntentGate.Intent.Act) {
                    replay.run(task, history, executor, ctx, track)?.let { place = it; acted = true }
                }
            }
        }

        private suspend fun runStep(step: Int): TaskState? {
            appendSteers(history, inbox)
            if (maxSteps != Int.MAX_VALUE) TurnPolicy.beforeStep(TurnSnapshot(step, maxSteps))?.let { history += ctx.notice(it.source, it.text) }
            appendRuntimeState(history, place, labels, step, progress.pending(step, afterFirstTool = firstToolStep == step - 1))
            _state.value = TaskState.Running(step, note, progress = progress.state(step))
            offer.refresh()
            var asked = now()
            tools.manualControl?.awaitAutomatic()
            val controlVersion = tools.manualControl?.version
            val routed = try {
                routedOrRedirect(inbox, history, offer.current, track, step, { asked = it }, previewFor(step))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return StopRules.modelFailed(e)
            }
            if (routed == null) {
                keepInterrupted(history, inbox, step)
                return null
            }
            tools.manualControl?.awaitAutomatic()
            if (controlVersion != tools.manualControl?.version) {
                history += ctx.notice("manual_control", "The screen changed. Read the current screen and reconsider the next step; the earlier proposed action was not executed.")
                return null
            }
            var (reply, used) = routed
            val proposed = reply.parts.firstActionCall()
            if (provenance.origin == RunOrigin.Ui && intentGate != null && proposed != null &&
                tools.verb(proposed.name).let { it !in DISCUSSION_LOOKUP_VERBS && it !in MEMORY_WRITE_VERBS }) {
                if (!intentAssessed) intent = assessIntent()
                if (intent == IntentGate.Intent.Discuss) {
                    // The proposed call has not been written into history and was not executed; ask again, giving only a chance to answer directly.
                    val discussion = history + ctx.notice("conversation_intent",
                        "The user is discussing or reviewing this time. Answer this question directly, without reading or operating apps, websites or other outside content.")
                    val direct = try { caller.askRouted(discussion, emptyList(), step, onText = previewFor(step)) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { return StopRules.modelFailed(e) }
                    reply = direct.first
                    used = direct.second
                }
            }
            val rawText = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
            val parsed = CompletionPlanBlock.extract(rawText)
            parsed.stage?.let { stages?.reported(it) }
            acceptProgress(parsed, step)
            val text = parsed.text
            val cleanParts = cleanReplyParts(reply.parts, text)
            history += Message(Role.Assistant, cleanParts, Author.Aira).also { caller.noteReply(it, used, reply.usage) }
            val calls = ReplyCalls(reply.parts) { acceptProgress(it, step) }
            note = text.ifEmpty { calls.action?.name ?: note }
            val tool = calls.action?.name
            val reason = calls.action?.let { tools.callReason(it.name, parseArgs(it.argsJson)) }
            val retryWaitMs = caller.lastRetryWaitMs
            val repliedAtMs = now()
            val latencyMs = repliedAtMs - asked - retryWaitMs
            // The text written with a call is the progress note, and the live line in the UI uses it first
            val narration = text.takeIf { !calls.isEmpty && it.isNotEmpty() }
            _state.value = TaskState.Running(step, note, tool, progress = progress.state(step), reason = reason, narration = narration,
                preview = text.takeIf { streamReplies && calls.isEmpty && it.isNotEmpty() })
            // A reply with calls is recorded after execution finishes: it depends on whether the port reported a password field
            fun recordReply(argsJson: String?) = emit(RunEvent.ModelReply(
                now(), step, RunEvent.clip(Redactor.text(text)), tool, argsJson,
                reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, latencyMs,
                if (caller.recordRoles) used.name else null, if (caller.recordRoles) caller.roleOf(used) else null, retryWaitMs = retryWaitMs,
                group = caller.groupOf(used),
                repliedAtMs = repliedAtMs,
            ))

            val first = calls.action
            return if (first == null) {
                handleAnswer(step, calls, text, reply.stopReason, ::recordReply)
            } else {
                handleTool(step, calls, first, reason, narration, ::recordReply)
            }
        }

        /** A reply with no calls: progress note, final answer, and the checks before handing over. */
        private suspend fun handleAnswer(
            step: Int,
            calls: ReplyCalls,
            text: String,
            stopReason: StopReason,
            recordReply: (String?) -> Unit,
        ): TaskState? {
            if (!calls.isEmpty) {
                recordReply(null)
                history += calls.results()
                if (++progressOnlyTurns >= 3) return StopRules.noAnswer()
                return null
            }
            track.after(null, ok = false, guard = false, changed = null, recovery = false, app = null)
            recordReply(null)
            // When the model gives the final answer, first take in any user interjection in flight, and then decide whether to hand over the answer.
            if (keepFinished(history, inbox)) return null
            // An empty reply or a half-sentence cut off by the output limit is not an answer: remind once, and end if it happens again
            if (text.isEmpty() || stopReason == StopReason.MaxTokens) {
                val n = TurnPolicy.afterEmpty(emptyNudged, truncated = text.isNotEmpty()) ?: return StopRules.noAnswer()
                emptyNudged = true
                history += ctx.notice(n.source, n.text)
                return null
            }
            emptyNudged = false
            // The tool call leaked into text as it was (the server did not parse it into a call): it is not an answer. Send back once to call again through the tool interface;
            // if it leaks again right away, end, and do not hand the raw markup to the user
            val leaked = LeakedToolCall.find(text, allToolNames)
            if (leaked != null) {
                if (leakNudged) return StopRules.toolCallAsText()
                leakNudged = true
                emit(RunEvent.State(now(), "tool_call_as_text", RunEvent.clip(leaked)))
                TurnPolicy.leakedToolCall(leaked).let { history += ctx.notice(it.source, it.text) }
                return null
            }
            // The user just consented or answered something and nothing was done afterwards: remind once to do as told or explain why not; after that check as usual
            val owed = owedFollowUp(answered).takeIf { !followUpNudged }
            if (owed != null) {
                followUpNudged = true
                TurnPolicy.followUp(owed).let { history += ctx.notice(it.source, it.text) }
                return null
            }
            val before = beforeAccept(text)
            if (before is BeforeAccept.Continue) {
                history += ctx.notice(Feedback["before_accept_source"], before.note)
                return null
            }
            val currentFacts = facts()
            if (!reviewFinalAnswer && currentFacts.unreadChange && !resultReadNudged) {
                resultReadNudged = true
                history += ctx.notice("operation_result", "The result of the last action has not been read yet. Look at the current screen first to confirm the actual state, then answer; if it cannot be read, say so plainly.")
                return null
            }
            // The answer's text is not in the language of the user's latest sentence: send back once to rewrite it whole; if still wrong after rewriting, hand it over anyway
            if (!languageNudged) {
                val mismatch = ReplyLanguage.mismatch(latestWords, text)
                if (mismatch != null) {
                    languageNudged = true
                    TurnPolicy.language(mismatch).let { history += ctx.notice(it.source, it.text) }
                    return null
                }
            }
            // A reply with no calls is the final answer; the product path only tidies the sources.
            val result = conclude(task, text, step, currentFacts, history)
            if (result != null) {
                // An interjection still arrived before handing over (during checking or tidying the sources): do not finish, carry on with it; if none, close the inbox, and later words are the next thing
                if (inbox?.closeUnlessSteered() == false) { keepFinished(history, inbox); return null }
                return result
            }
            return null
        }

        /** A reply with calls: batch steps, the confirmation gate, single-step execution and the closing judgement after execution. */
        private suspend fun handleTool(
            step: Int,
            calls: ReplyCalls,
            first: Part.ToolCall,
            reason: String?,
            narration: String?,
            recordReply: (String?) -> Unit,
        ): TaskState? {
            emptyNudged = false
            leakNudged = false
            progressOnlyTurns = 0
            acted = true
            if (firstToolStep == null) firstToolStep = step
            // Something else was done after the answer: that answer counts as having a follow-up
            answered = null

            if (stages != null && tools.verb(first.name) !in setOf(Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser)) {
                stages.planIfNeeded(latestWords, intentJudge ?: model)
            }
            trace?.toolStarted(step, first.name, first.id, now())
            val args = parseArgs(first.argsJson)

            // The step the user just consented to is done on its own: steps in a batch carry no consent, and mixing it in would be blocked by the gate, and the consent might be used up or voided by another step
            if (((flags.batchSteps && first.name == DO_STEPS_TOOL) || tools.composite(first.name)) && confirmations?.hasGrant == true) {
                val content = buildJsonObject {
                    put("ok", false); put("error", "approved_step_first"); put("message", APPROVED_STEP_FIRST); put("recoverable", true)
                }
                history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true))
                recordReply(if (first.name == DO_STEPS_TOOL) BatchRunner.redactArgs(first.argsJson) else Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                recorder.result(step, first.name, tools.verb(first.name), content, JsonObject(emptyMap()), null, null, 0, "model", first.id)
                track.after(tools.verb(first.name), ok = false, guard = false, changed = null, recovery = false, app = null)
                return null
            }
            if (flags.batchSteps && first.name == DO_STEPS_TOOL) {
                val end = batch(first, calls, history, offer.current, guards, executor, track, eachLoop, step, note, first.name, reason, narration, recordReply = recordReply,
                    app = { place = it }, steerWaiting = { inbox?.hasSteers() == true },
                    noteVerdicts = { s, sub, v ->
                        // Like a single step it counts stuck reminders and repeated input of the same text
                        val typed = StuckAdvice.typedText(tools.verb(s.tool), parseArgs(s.argsJson), sub?.content)
                        stuckAdvice(v, typed)
                    })
                if (end != null) return end
                if (progress.plan.complete) return finalTurn(task, history, offer.current, step + 1, labels, place, recorder, facts(), inbox, progress, Closeout.Completed)
                return null
            }

            val verb = tools.verb(first.name)
            val offScreen = tools.offScreen(first.name)
            val running = TaskState.Running(step, note, first.name, progress = progress.state(step), reason = reason, narration = narration)
            gateState = running
            var advice: String? = null
            var waitsForUser = false
            val action = executor.run(first, Origin.Model(step), object : FollowUp {
                override suspend fun resolve(exec: ToolExecution): ToolExecution? {
                    var e = exec
                    (e.outcome as? Outcome.Confirm)?.let { e = user.confirm(it, step, running) }
                    // For those that must wait for the user (follow-up, takeover): before waiting record this reply first, and if the task is cancelled while waiting the run record still keeps it
                    waitsForUser = e.outcome is Outcome.Input || e.outcome is Outcome.Takeover
                    if (waitsForUser) recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                    // The answer to a follow-up (or a timeout) is this call's tool result, and the call and result are paired
                    (e.outcome as? Outcome.Input)?.let { o ->
                        e = user.input(o, running)
                        if (e.content["ok"] == JsonPrimitive(true)) answered = o.prompt
                    }
                    // Wait until handed back, and the outcome of handing back is this call's tool result; cancelling the task ends it there
                    (e.outcome as? Outcome.Takeover)?.let { e = user.takeover(it, running) ?: return null }
                    return e
                }

                override suspend fun present(exec: ToolExecution, verdicts: List<GuardVerdict>): Presented {
                    val e = exec
                    val a = stuckAdvice(verdicts, StuckAdvice.typedText(verb, args, e.content))
                    advice = a
                    val content = if (verdicts.isEmpty() && advice == null) e.content
                    else JsonObject(e.content +
                        (if (verdicts.isEmpty()) emptyMap() else mapOf("guard" to JsonArray(verdicts.map { it.toJson() }))) +
                        (advice?.let { mapOf("advice" to JsonPrimitive(it)) } ?: emptyMap()))
                    val isError = (e.content["ok"] as? JsonPrimitive)?.booleanOrNull == false
                    history += calls.results(Part.ToolResult(first.id, ScreenElementTable.text(content, flags.tablesAtBirth && !isError), isError, e.observations.map { it.tag }))
                    // The original text is recorded only when the port explicitly says "not a password field"
                    val secret = (e.content["secret"] as? JsonPrimitive)?.booleanOrNull != false
                    if (!waitsForUser) recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secret))
                    return Presented(e, content)
                }

                override fun refused(content: JsonObject) {
                    history += calls.results(Part.ToolResult(first.id, content.toString(), isError = true))
                    recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                }

                // A step that is not on the screen and needs asking (a root command that changes things): ask on the spot with the same confirmation card as for payments, and the declaration is this step itself
                override suspend fun approve(request: ConfirmationRequest): ToolExecution =
                    user.confirm(Outcome.Confirm(request, request.app), step, running)
            })
            val ran = when (action) {
                is ActionOutcome.Cancelled -> return TaskState.Cancelled
                is ActionOutcome.Refused -> {
                    guards.stop?.let {
                        recordReply(Redactor.args(tools.verb(first.name), first.argsJson, secretField = true))
                        return StopRules.guard(it)
                    }
                    // An app permission refusal was already handed to the model as a tool result by the execution entry: the task does not end, and the model changes route or explains to the user
                    if (AppAccessDenied.isAppAccessCode(action.code) || action.code == com.ganguydhrubo.aira.core.run.ManualControl.CHANGED) {
                        track.after(tools.verb(first.name), ok = false, guard = false, changed = null, recovery = false, app = null)
                        return null
                    }
                    // A single model step can only be stopped by a guard, blocked by the confirmation gate, or not done because it acts on Aira itself; any other refusal explanation means the execution entry and this disagree
                    check(action.hit != null || action.code == Refusals.OWN_APP) { "unexpected refusal ${action.code} for ${first.name}" }
                    // Blocked by the confirmation gate: not counted in the failure breaker, handed to the model to go through the confirmation flow
                    track.after(tools.verb(first.name), ok = false, guard = action.before.isNotEmpty(), changed = null, recovery = false, app = null)
                    return null
                }
                is ActionOutcome.Ran -> action
            }
            val exec = ran.exec
            val noNewData = newData.after(verb, exec)
            if (noNewData) emit(RunEvent.State(now(), "no_new_data", NewDataTracker.LIMIT.toString()))
            if (verb == Verb.HandToUser && (args["reason"] as? JsonPrimitive)?.contentOrNull == PAYMENT) paymentHandedOver = true
            val isError = (exec.content["ok"] as? JsonPrimitive)?.booleanOrNull == false
            noteResultEvents(verb, exec.content)
            exec.place?.let { place = it }
            track.after(tools.verb(first.name), !isError, ran.verdicts.isNotEmpty() || advice != null, exec.changed, false, exec.place?.name)
            if (eachLoop.feed(verb, !isError)) {
                history += ctx.notice(EACH_LOOP_SOURCE, Feedback.format("loop.repeating_items", "count" to EachLoopDetector.REPEATS))
                track.markRecovery()
            }
            val picture = ran.picture
            val shotId = ran.shotId
            if (picture != null && shotId != null) {
                record { sink.media(shotId, picture) }
                media.getOrPut(step) { mutableListOf() } += shotId
                emit(RunEvent.Media(now(), shotId, step, RunEvent.placeLabel(place)))
            }

            val stopNow = guards.stop ?: executor.offScreenStop
            val end = StopRules.afterAction(exec.outcome, stopNow)
            if (end != null) {
                // The user just added words when the model itself said it cannot be done (end_not_done): do not finish, carry on with this sentence; a guard stop still ends it
                if (stopNow == null && exec.outcome is Outcome.Failure && inbox?.closeUnlessSteered() == false) {
                    appendSteers(history, inbox)
                    return null
                }
                return end
            }

            if (exec.images.isNotEmpty()) {
                // An image file that was read is not a screen picture, and carries no screenshotId
                history += Message(Role.User, listOf(Part.Text(NoticePolicy.imageNote(verb, offScreen))) +
                    exec.images.mapIndexed { i, img -> tools.modelImage(img, if (offScreen) null else exec.imageIds.getOrNull(i)) }, Author.Aira)
            }
            for (lookup in NoticePolicy.knowledgeAfter(verb, exec.place, !isError)) when (lookup) {
                is KnowledgeLookup.App -> injectKnowledge(history, knowledge?.byPackage(lookup.pkg), lookup.pkg)
                // The same knowledge is not injected twice
                is KnowledgeLookup.Site -> if (visitedSites.add(lookup.host)) injectKnowledge(history, knowledge?.byDomain(lookup.host), null)
            }
            if (progress.plan.complete) return finalTurn(task, history, offer.current, step + 1, labels, place, recorder, facts(), inbox, progress, Closeout.Completed)
            if (noNewData) return finalTurn(task, history, offer.current, step + 1, labels, place, recorder, facts(), inbox, progress, Closeout.NoNewData)
            return null
        }
    }

    companion object {
        const val STEER_MARKER = "<user_interjection>"
        const val DEFAULT_MAX_STEPS = 60
        /** A normal task has no fixed step cutoff; an explicit step budget is used only for evaluation and child tasks with a set limit. */
        const val UNLIMITED_STEPS = Int.MAX_VALUE
        /** The note for this step in the UI during checking. */
        const val VERIFYING_NOTE = "Verifying the result"
        val APPROVED_STEP_FIRST: String get() = Feedback["approved_step_first"]
        /** Where some places in the answer still did not match after being sent back once, the outcome explanation begins like this (the UI also marks them one by one by [TaskState.Succeeded.unconfirmed]). */
        const val UNCONFIRMED_NOTE = "Unconfirmed: "
        /** The reason when hand_to_user hands a payment to the user; a payment is irreversible, and the answer needs a separate check. */
        internal const val PAYMENT = "payment"
        /** The source label for the per-item working repeat reminder. */
        internal const val EACH_LOOP_SOURCE = "each loop"
        const val DEFAULT_INPUT_TIMEOUT_MS = 15 * 60_000L
        /** The reminder in the tool result after a takeover is handed back (UI tests recognise it by it). */
        val HANDBACK_NOTE: String get() = UserExchange.HANDBACK_NOTE

        /** The user tapped "I finished it myself". */
        val USER_FINISHED_NOTE: String get() = Feedback["user_finished_note"]
    }

    internal fun now() = clock()

    internal fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    internal inline fun record(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A failed record does not affect the task
        }
    }

    internal fun emit(e: RunEvent) = record { sink.event(e) }

    internal fun ended(end: TaskState?): RunEvent.TaskEnded = when (end) {
        // Checked but could not be verified (including ones marked unconfirmed): recorded as unverified, the same wording as in evaluation and the conversation record
        is TaskState.Succeeded -> RunEvent.TaskEnded(now(), if (end.doubtful) "unverified" else "succeeded", Redactor.text(end.answer))
        is TaskState.Failed -> RunEvent.TaskEnded(now(), "failed", Redactor.text(end.reason), end.kind.name.lowercase())
        TaskState.Cancelled -> RunEvent.TaskEnded(now(), "cancelled", "Cancelled")
        else -> RunEvent.TaskEnded(now(), "error", "The task ended unexpectedly")
    }

    internal fun waitingEvent(s: TaskState): RunEvent.State = when (s) {
        is TaskState.Held -> RunEvent.State(now(), s.reason.code, detail(s.reason.why))
        else -> RunEvent.State(now(), s::class.simpleName.orEmpty(), "")
    }
}

/** The wording by which the user names the web (also added before the goal when evaluation forces the web channel). */
private const val WEB_CHANNEL_PREFIX = "Use the web"
