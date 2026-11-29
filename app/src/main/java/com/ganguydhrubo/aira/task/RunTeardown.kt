package com.ganguydhrubo.aira.task

import android.util.Log
import com.ganguydhrubo.aira.BuildConfig
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.agent.JudgedOutcome
import com.ganguydhrubo.aira.core.agent.LearnGate
import com.ganguydhrubo.aira.core.agent.OutcomeJudge
import com.ganguydhrubo.aira.core.agent.RunOutcome
import com.ganguydhrubo.aira.core.agent.StopSummary
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.assembly.knownTools
import com.ganguydhrubo.aira.core.learn.knowledge.AppKnowledgeDrafter
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.learn.memory.MemoryExtractor
import com.ganguydhrubo.aira.core.learn.memory.MemoryStore
import com.ganguydhrubo.aira.core.learn.memory.TaskMemoryRecorder
import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.proactive.NoticeRuns
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.learn.replay.RouteRecorder
import com.ganguydhrubo.aira.core.run.RunProvenance
import com.ganguydhrubo.aira.core.learn.skills.SkillDrafter
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.tool.ToolIndex
import com.ganguydhrubo.aira.memory.MemoryRuntime
import com.ganguydhrubo.aira.knowledge.FileRouteStore
import com.ganguydhrubo.aira.record.RunStore
import com.ganguydhrubo.aira.settings.MemorySwitches
import com.ganguydhrubo.aira.ui.ToolLabels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.UUID

/** A set of runtime dependencies for learning; assembled at the start of execute and read by the wrap-up/learning stage. */
internal class LearnKit(
    val switches: MemorySwitches, val memory: MemoryStore?, val utterances: UserUtterances?, val dispatcher: ToolDispatcher,
    val agent: AgentLoop, val catalog: GuideCatalog, val knowledge: KnowledgeStore,
    val model: ChatModel, val light: ChatModel?, val runStore: RunStore?,
    val routesOn: Boolean, val priorTurns: List<Turn>,
)

/**
 * Account and learning after wrap-up (breakpoint account, stop account, outcome judgement, memory extraction, route recording). The matching functions of the old TaskRun moved here as a whole.
 * The transient TaskRun fields it needs to read are injected through lambdas.
 */
internal class RunTeardown(
    private val service: TaskService,
    private val conversationId: String,
    private val goal: String,
    private val state: TaskRunState,
    private val kit: () -> LearnKit?,
    private val env: TaskEnvironment,
    private val memoryRuntime: MemoryRuntime,
    private val snapshot: () -> TaskModelSnapshot?,
    private val routeStore: FileRouteStore,
    private val workflowAttemptId: () -> String?,
    private val noticeTainted: () -> Boolean,
    private val provenance: () -> RunProvenance,
) {
    /** Breakpoint account after a real failure: built only from the record, does not ask the model again, and does not rewrite a short failure reason into success. */
    suspend fun checkpointSummary(): String? {
        val k = kit()
        val runId = state._runId.value
        val recorded = withContext(Dispatchers.IO) {
            try {
                runId?.let { id -> k?.runStore?.events(id) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        val events = recorded?.takeIf { StopSummary.worthSaying(it, null) } ?: synchronized(state.activityLog) { state.activityLog.toList() }
        if (!StopSummary.worthSaying(events, null)) return null
        val lang = com.ganguydhrubo.aira.i18n.AppLanguage.resolved(service).tag
        val labels = ToolLabels(knownTools())
        return StopSummary.plain(k?.agent?.taskText ?: goal, events, null, labels::label, {
            ConfirmationNotifier.appLabel(service, it)
        }, language = lang)
    }

    /**
     * After the user stops: write a few lines of account from what was already done in this run (see [StopSummary]), reading only the run record and operating nothing more.
     * The light model is preferred, the main model if none is set; with no model, an error or a timeout it is built directly from the record. Null when there is nothing to account for.
     */
    suspend fun stopSummary(draft: String?): String? {
        val k = kit()
        val runId = state._runId.value
        val recorded = withContext(Dispatchers.IO) { runId?.let { id -> runCatching { k?.runStore?.events(id) }.getOrNull() } }
        val events = recorded?.takeIf { e -> e.any { it is RunEvent.Activity } } ?: synchronized(state.activityLog) { state.activityLog.toList() }
        if (!StopSummary.worthSaying(events, draft)) return null
        // A run that stopped before assembly finished also uses the snapshot taken at the start; never re-read settings that have changed during wrap-up.
        val (main, light) = if (k != null) k.model to k.light else snapshot()?.let { it.main to it.light } ?: (null to null)
        val lang = com.ganguydhrubo.aira.i18n.AppLanguage.resolved(service).tag
        val labels = ToolLabels(knownTools())
        return StopSummary(light ?: main, main, language = lang).summarize(k?.agent?.taskText ?: goal, events, draft, labels::label) {
            ConfirmationNotifier.appLabel(service, it)
        }
    }

    /**
     * Called after the result is handed to the user (does not slow down or change the answer handed over): judge the outcome of the answer against what the user asked ([OutcomeJudge], light model preferred),
     * record it into the run record and this turn of the conversation; only successful ones ([LearnGate]) record a route and mark a replayed route as successful.
     * Abandoned, failed and cancelled runs are not judged (the outcome is already clear) and return null; if it cannot be judged it is [RunOutcome.Unknown].
     */
    suspend fun settleOutcome(end: TaskState, conversations: ConversationStore): JudgedOutcome? {
        val k = kit() ?: return null
        if (end !is TaskState.Succeeded) return null
        val judged = OutcomeJudge(k.light ?: k.model, k.model).judge(k.agent.taskText ?: goal, end.answer, k.priorTurns)
        val runId = state._runId.value
        if (runId != null) withContext(Dispatchers.IO) {
            k.runStore?.append(runId, judged.event(System.currentTimeMillis()))
            if (BuildConfig.DEBUG) k.runStore?.mirrorToExternal(runId)
            runCatching { conversations.updateTurn(conversationId, runId) { it.copy(result = judged.outcome.wire) } }
                .onFailure { Log.w(TAG, "could not save run outcome", it) }
        }
        k.agent.noteOutcome(judged.outcome)
        // Only successful runs are recorded as routes; taken from the run events saved on disk
        if (workflowAttemptId() == null && runId != null && LearnGate.shouldSaveRoute(k.routesOn, end, judged.outcome, runId, goal)) k.runStore?.let { s ->
            saveRoute(goal, withContext(Dispatchers.IO) { s.events(runId) }, k.dispatcher.index)
        }
        return judged
    }

    /**
     * Called after the result notification is sent: record the result of the personal skills used, extract memory, draft skills, attach the notice to this turn's result card and save it into the conversation.
     * It runs in a process-level scope and is not interrupted when the service exits.
     */
    suspend fun learnAfter(end: TaskState, outcome: RunOutcome?, conversations: ConversationStore) {
        rememberTask()
        val k = kit() ?: return
        val runId = state._runId.value
        val learning = RunLearning(
            k.switches, k.memory, memoryRuntime.skills(), k.catalog,
            extractor = k.memory?.let { MemoryExtractor(k.light ?: k.model) },
            drafter = SkillDrafter(k.model),
            appDrafter = AppKnowledgeDrafter(k.light ?: k.model),
            appDrafts = memoryRuntime.appKnowledge(),
            screenMaps = memoryRuntime.screenMaps(),
            ids = { UUID.randomUUID().toString() },
            autoApprove = env.evalHooks.autoApproveSkillDrafts,
            yieldToForeground = { while (service.hasActiveRuns()) delay(500) },
        )
        val notes = learning.learn(RunAftermath(
            conversationId, runId, k.agent.taskText ?: goal, end, k.utterances.takeIf { k.memory != null }?.all.orEmpty(), k.dispatcher.savedChanges, k.agent.usedMemoryIds,
            k.dispatcher.definitions().map { it.name }.toSet(), k.dispatcher.index,
            events = { withContext(Dispatchers.IO) { runId?.let { k.runStore?.events(it) }.orEmpty() } },
            origin = provenance().origin,
            knowledge = k.knowledge,
            outcome = outcome ?: RunOutcome.Unknown,
            noticeTainted = noticeTainted() || k.agent.carriedObserved,
        ))
        if (runId == null || notes.memoryNotes.isEmpty() && notes.usedMemory.isEmpty() && notes.skillNotes.isEmpty()) return
        memoryRuntime.publish(notes)
        withContext(Dispatchers.IO) {
            runCatching {
                conversations.updateTurn(conversationId, runId) { it.copy(memoryNotes = notes.memoryNotes, usedMemory = notes.usedMemory, skillNotes = notes.skillNotes) }
            }.onFailure { Log.w(TAG, "could not save memory notes", it) }
        }
    }

    /**
     * After the task ends: record a cross-session summary from the events of this run (does not slow down delivery, and a failure does not affect the task outcome).
     */
    private suspend fun rememberTask() {
        val runId = state._runId.value ?: return
        val settings = memoryRuntime.settings()
        if (!settings.switches.value.taskMemoryEnabled) return
        val events = withContext(Dispatchers.IO) { runCatching { kit()?.runStore?.events(runId) }.getOrNull() } ?: return
        val labels = ToolLabels(knownTools())
        val recorded = TaskMemoryRecorder.record(goal, events, System.currentTimeMillis(), UUID.randomUUID().toString(), labels::label) {
            ConfirmationNotifier.appLabel(service, it)
        } ?: return
        val task = NoticeRuns.summary(recorded, events, noticeTurnInContext = noticeTainted())
        withContext(Dispatchers.IO) {
            if (!settings.switches.value.taskMemoryEnabled) return@withContext
            runCatching { memoryRuntime.taskMemory().add(task) }
                .onFailure { Log.w(TAG, "task memory not saved", it) }
        }
    }

    /** A successful run is recorded as a route; if it cannot be recorded (should not be recorded, disk write failed) the task outcome is not affected. */
    private suspend fun saveRoute(goal: String, events: List<RunEvent>, tools: ToolIndex) = withContext(Dispatchers.IO) {
        runCatching {
            val route = RouteRecorder.record(goal, events, System.currentTimeMillis(), tools) ?: return@runCatching
            val versions = route.packages.mapNotNull { p ->
                runCatching { service.packageManager.getPackageInfo(p, 0).versionName }.getOrNull()?.let { p to it }
            }.toMap()
            routeStore.putReplacing(route.copy(appVersions = versions))
        }.onFailure { Log.w(TAG, "route not saved", it) }
    }

    private companion object {
        const val TAG = "AiraTask"
    }
}
