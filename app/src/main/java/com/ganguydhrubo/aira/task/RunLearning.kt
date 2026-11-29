package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.general.NOTICES_READ
import com.ganguydhrubo.aira.core.proactive.ObservedContext
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.core.agent.LearnGate
import com.ganguydhrubo.aira.core.agent.RunOutcome
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.learn.knowledge.FrontMatter
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.learn.knowledge.AppKnowledgeDrafter
import com.ganguydhrubo.aira.core.learn.knowledge.AppKnowledgeDraftStore
import com.ganguydhrubo.aira.core.learn.knowledge.AppKnowledgeStage
import com.ganguydhrubo.aira.core.learn.knowledge.AppRunInput
import com.ganguydhrubo.aira.core.learn.memory.Change
import com.ganguydhrubo.aira.core.learn.memory.MemoryExtractor
import com.ganguydhrubo.aira.core.learn.memory.MemorySource
import com.ganguydhrubo.aira.core.learn.memory.MemoryStore
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.screen.observation.PlaceKind
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.learn.skills.DraftInput
import com.ganguydhrubo.aira.core.learn.skills.DraftResult
import com.ganguydhrubo.aira.core.learn.skills.Eligibility
import com.ganguydhrubo.aira.core.learn.skills.PersonalSkills
import com.ganguydhrubo.aira.core.learn.skills.SkillDrafter
import com.ganguydhrubo.aira.core.learn.skills.SkillFollow
import com.ganguydhrubo.aira.core.learn.skills.SkillNote
import com.ganguydhrubo.aira.core.learn.skills.SkillOutcomes
import com.ganguydhrubo.aira.core.learn.skills.SkillResult
import com.ganguydhrubo.aira.core.learn.skills.SkillStatus
import com.ganguydhrubo.aira.core.screen.map.ScreenMapBuilder
import com.ganguydhrubo.aira.core.screen.map.ScreenMapGrower
import com.ganguydhrubo.aira.core.screen.map.ScreenMapStore
import com.ganguydhrubo.aira.memory.RunNotes
import com.ganguydhrubo.aira.settings.MemorySwitches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.ganguydhrubo.aira.core.tool.ToolIndex

/** All the material needed for learning after a run ends; handed over by [TaskRun] when the task finishes. */
data class RunAftermath(
    val conversationId: String,
    val runId: String?,
    val goal: String,
    val end: TaskState,
    /** What the user said this time; empty when memory is off. */
    val utterances: List<String>,
    /** Changes written by memory_save / memory_edit during the task. */
    val saved: List<Change>,
    val usedMemory: List<String>,
    val toolNames: Set<String>,
    /** Actions done, looked up by tool name. */
    val tools: ToolIndex,
    /** Events of this run (read from the run record); empty if they cannot be read. */
    val events: suspend () -> List<RunEvent>,
    val origin: RunOrigin = RunOrigin.Ui,
    val knowledge: KnowledgeStore? = null,
    /** The outcome judged after the answer was handed over; learning from successes ([LearnGate]) uses only this. [RunOutcome.Unknown] if not judged or never judged. */
    val outcome: RunOutcome = RunOutcome.Unknown,
    /**
     * This conversation has a notice reminder ([com.ganguydhrubo.aira.core.agent.NoticeTurn]), or this task started with a piece taken from notifications
     * ([com.ganguydhrubo.aira.core.proactive.ObservedContext]): what the user says here is mostly a reply to a notice someone else wrote
     * ("OK, do as he said"), so, like a task that read a web page, memory is not extracted from it automatically. What the user explicitly asks to remember (memory_save) is not affected.
     */
    val noticeTainted: Boolean = false,
)

/**
 * After the task ends: record the result of the personal skills used and of app knowledge on trial (they may be disabled automatically, promoted to official, or archived), extract memory from what the user said,
 * and draft skills from successful tasks; for apps that were operated, draft revisions to the knowledge from successful, unsuccessful and bumpy runs (see [AppKnowledgeDrafter]).
 * Success is counted by the outcome judged after the answer was handed over ([RunAftermath.outcome]), not by "the answer was handed over", and the final check ([LearnGate]) need not have run.
 * All of it runs in a background coroutine after the result notification is sent ([launchAfter]); an error in any step does not affect the task outcome.
 *
 * One more case where no draft is made: this run followed a replayed route ([RunEvent.Replay] has matching steps), so the route is already remembered,
 * and drafting again would only copy the same route. Ones that used only a few batched steps (do_steps) are drafted as usual, because the model planned those itself.
 */
class RunLearning(
    private val switches: MemorySwitches,
    /** Null when the master memory switch is off. */
    private val store: MemoryStore?,
    private val skills: PersonalSkills,
    private val catalog: GuideCatalog,
    private val extractor: MemoryExtractor?,
    private val drafter: SkillDrafter?,
    private val ids: () -> String,
    /** Evaluation hook: accept the draft as soon as it is made (the training round). */
    private val autoApprove: Boolean = false,
    private val yieldToForeground: suspend () -> Unit = {},
    private val appDrafter: AppKnowledgeDrafter? = null,
    private val appDrafts: AppKnowledgeDraftStore? = null,
    /** Screenshot store for each app; when null, no pictures are built at the end. */
    private val screenMaps: ScreenMapStore? = null,
) {
    suspend fun learn(a: RunAftermath): RunNotes {
        yieldToForeground()
        val events = guarded(emptyList()) { a.events() }
        growGraphs(a, events)
        val used = events.filterIsInstance<RunEvent.SkillUsed>()
        // Skills that were followed (ones only read do not count): both recording the result and whether to draft depend on this
        val followed = SkillFollow.followed(events, used, a.tools, catalog::skillPlaces)
        val skillNotes = recordOutcomes(followed, used, a.end, a.outcome).toMutableList()
        // App knowledge on trial and personal skills are counted by the same kind of result: cancelled and unjudged ones are not recorded
        val trial = SkillOutcomes.resultOf(a.end, a.outcome)?.takeIf { it != SkillResult.unreviewed }
        val trialNames = events.filterIsInstance<RunEvent.State>().filter { it.name == "knowledge_trial_used" }.map { it.detail }.distinct()
        if (trial != null) trialNames.forEach { name -> guarded(null) { appDrafts?.recordTrial(name, trial == SkillResult.verified) } }

        val changes = a.saved.toMutableList()
        val store = store
        val extractor = extractor
        // With no run ID there is nowhere to attach the notice; the user could neither see it nor undo it: do not extract
        val learnable = a.origin == RunOrigin.Ui && a.end is TaskState.Succeeded
        val readWeb = events.filterIsInstance<RunEvent.Observed>().any { it.place?.kind in setOf(PlaceKind.Site, PlaceKind.Page) }
        // A task that read notices is like one that read web pages: what the user says this time is mostly a reply to what someone else wrote, so do not extract automatically
        val readNotices = events.filterIsInstance<RunEvent.Activity>().any { it.label == NOTICES_READ }
            // Likewise if the task started with a piece taken from notifications (the run record has that entry; when the record cannot be read there is also a.noticeTainted)
            || events.filterIsInstance<RunEvent.State>().any { it.name == ObservedContext.RUN_STATE }
        if (learnable && !readWeb && !readNotices && !a.noticeTainted && a.runId != null && store != null && extractor != null && switches.autoRemember && a.utterances.isNotEmpty()) {
            val now = store.clock()
            changes += guarded(emptyList()) {
                yieldToForeground()
                extractor.extract(a.utterances, MemoryExtractor.related(a.utterances, store.items.value), store) { q ->
                    MemorySource("user_said", q, a.conversationId, now, a.origin.name)
                }
            }
        }

        // Methods are learned only from successes: if the answer honestly says it did not succeed, did only part of it, or was not judged, do not draft
        val done = learnable && LearnGate.done(a.end, a.outcome)
        if (done) draft(a, events, followed.toList())?.let(skillNotes::add)
        // App knowledge also learns from unsuccessful and bumpy runs (whether it is worth it is judged by AppKnowledgeDrafter from what happened)
        if (a.origin == RunOrigin.Ui) skillNotes += draftApps(a, events)
        return RunNotes(a.conversationId, a.runId.orEmpty(), MemoryExtractor.notes(changes), a.usedMemory, skillNotes)
    }

    /**
     * Each skill is read, changed and written separately (so results recorded by other tasks at the same time are not lost); an error in one does not affect the others.
     * The result is recorded only on the skill followed in this run ([followed], see [SkillFollow]): ones only read are not recorded;
     * when more than one skill was followed the result cannot be attributed, so none is recorded, so that an unused skill is not recorded as failed and disabled (#569).
     */
    private suspend fun recordOutcomes(followed: Set<String>, used: List<RunEvent.SkillUsed>, end: TaskState, outcome: RunOutcome): List<SkillNote> {
        val result = SkillOutcomes.resultOf(end, outcome) ?: return emptyList()
        if (followed.size != 1) return emptyList()
        return used.filter { it.name in followed }.groupBy { it.name }.mapNotNull { (name, uses) ->
            val next = guarded(null) {
                skills.update(name) { s -> if (s.status == SkillStatus.active || s.status == SkillStatus.trial) SkillOutcomes.record(s, result, followed = true) else null }
            } ?: return@mapNotNull null
            when (next.status) {
                SkillStatus.suspended -> SkillNote(tr(R.string.skill_suspended, name), suspended = name)
                SkillStatus.active -> if (uses.isNotEmpty() && result == SkillResult.verified) SkillNote(tr(R.string.skill_verified, name)) else null
                else -> null
            }
        }
    }

    private suspend fun draft(a: RunAftermath, events: List<RunEvent>, used: List<String>): SkillNote? {
        val d = drafter ?: return null
        val runId = a.runId ?: return null
        if (!switches.learnSkills) return null
        if (events.any { it is RunEvent.Replay && it.matched }) return null
        // One that succeeded by following a personal skill records the result only once and is not drafted again; ones only read and not followed do not block drafting (this one succeeded on its own)
        val followed = used.firstOrNull().takeIf { SkillOutcomes.resultOf(a.end, a.outcome) == SkillResult.verified }
        val done = a.end as? TaskState.Succeeded
        if (Eligibility.check(events, followed, a.tools, done = LearnGate.done(a.end, a.outcome)) != null) return null
        val r = guarded(null) {
            yieldToForeground()
            d.draft(DraftInput(runId, a.goal, done?.answer.orEmpty(), done?.sources.orEmpty(), events, a.toolNames, a.tools), skills, catalog)
        }
        val draft = r as? DraftResult.Draft ?: return null
        // This is an update to a draft awaiting confirmation: write back to that draft, do not start another
        val id = draft.replacesPending ?: ids()
        guarded(Unit) { skills.putPending(id, draft.skill) }
        if (autoApprove) {
            guarded(null) { skills.approve(id) }
            return null
        }
        val description = FrontMatter.parse(draft.skill.markdown).first["description"] as? String ?: draft.skill.name
        return SkillNote(tr(R.string.skill_learned, description), draftId = id)
    }

    /** Judge once for each app that was operated and has knowledge entries; if the same app already has a revision awaiting confirmation, do not draft again. */
    private suspend fun draftApps(a: RunAftermath, events: List<RunEvent>): List<SkillNote> {
        val drafter = appDrafter ?: return emptyList()
        val drafts = appDrafts ?: return emptyList()
        val knowledge = a.knowledge ?: return emptyList()
        val runId = a.runId ?: return emptyList()
        if (!switches.learnSkills) return emptyList()
        val run = AppRunInput(runId, a.goal, a.end, a.outcome, events, a.tools)
        return AppKnowledgeDrafter.touched(events, a.tools, knowledge).mapNotNull { app ->
            if (guarded(true) { drafts.all().any { it.appName == app.name && it.stage == AppKnowledgeStage.Draft } }) return@mapNotNull null
            val current = guarded(null) { drafts.inUse(app.name) }
            val draft = guarded(null) {
                yieldToForeground()
                drafter.draft(run, app, knowledge.builtIn(app.name), current, ids(), events.lastOrNull()?.atMs ?: 0L)
            } ?: return@mapNotNull null
            if (!guarded(false) { drafts.putPending(draft) }) return@mapNotNull null
            SkillNote(tr(if (draft.revises != null) R.string.skill_app_revised else R.string.skill_app_draft, app.display))
        }
    }

    /** An error in any learning step does not affect the other steps; cancellation is thrown outward as usual. */
    private suspend fun <T> guarded(fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        fallback
    }

    /** Build the end-of-run picture: replay this run's events to get screen/edge fragments and merge them into the stored picture by screen id. A failure is only counted and does not affect the task outcome. */
    private suspend fun growGraphs(a: RunAftermath, events: List<RunEvent>) {
        val store = screenMaps ?: return
        if (a.origin != RunOrigin.Ui) return
        val fragments = ScreenMapBuilder().apply(a.runId ?: "", events)
        if (fragments.isEmpty()) return
        guarded(Unit) {
            withContext(Dispatchers.IO) { ScreenMapGrower.grow(store, fragments) }
        }
    }

    companion object {
        /** Send the result notification first, then learn in the background: the user sees the result first, and it does not matter that learning is a bit slower. */
        suspend fun launchAfter(scope: CoroutineScope, notify: suspend () -> Unit, learn: suspend () -> Unit): Job {
            notify()
            return scope.launch { learn() }
        }
    }
}
