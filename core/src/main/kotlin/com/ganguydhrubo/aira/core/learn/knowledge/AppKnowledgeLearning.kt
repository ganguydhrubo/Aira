package com.ganguydhrubo.aira.core.learn.knowledge

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.LearnGate
import com.ganguydhrubo.aira.core.agent.RunOutcome
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.learn.memory.SensitiveFilter
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.learn.skills.ActionDigest
import com.ganguydhrubo.aira.core.learn.skills.ActionLine
import com.ganguydhrubo.aira.core.learn.skills.Eligibility
import com.ganguydhrubo.aira.core.learn.skills.SkillDrafter
import com.ganguydhrubo.aira.core.tool.ToolIndex
import com.ganguydhrubo.aira.core.tool.Verb
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

@Serializable
enum class AppKnowledgeStage { Draft, Trial, Verified, Archived }

/**
 * One version of a self-learned knowledge addition for an app (a short list of facts only, appended after this app's description).
 * [lesson]: learned from a run that failed or went awkwardly; [revises]: the addition in use for this app when drafting, which this one revises (null for the first addition).
 */
@Serializable
data class AppKnowledgeDraft(val id: String, val appName: String, val packageName: String,
    val markdown: String, val sourceRun: String, val stage: AppKnowledgeStage, val createdAt: Long,
    val trialOutcomes: List<Boolean> = emptyList(), val lesson: Boolean = false, val revises: String? = null,
    /** The app name shown to the user (e.g. "Settings"); old records do not have it, and the UI falls back to [appName]. */
    val display: String = "")

/** The self-learned addition appended after the app description when injected; while [trial] is true it is still on trial and has been used by tasks that did not get done. */
data class LearnedNote(val text: String, val trial: Boolean)


/**
 * Self-learned app knowledge. Each app has at most one awaiting confirmation ([AppKnowledgeStage.Draft]) and only one is injected ([inUse]).
 * An accepted revision temporarily stands in for the one it revises during the trial (that one is neither injected nor deleted); only when the revision becomes official is the old one archived, and if the revision is archived the old one comes back.
 */
interface AppKnowledgeDraftStore {
    fun all(): List<AppKnowledgeDraft>
    /** If the same app already has one awaiting confirmation, or [AppKnowledgeDraft.revises] is not the one currently injected (an outdated revision), it is not accepted and false is returned. */
    fun putPending(draft: AppKnowledgeDraft): Boolean
    /**
     * A revision of something other than the one currently injected (outdated) is not accepted: it is archived on the spot and false is returned. After accepting, archiving and trial changes alter the one in use,
     * the outdated revisions awaiting confirmation for the same app are archived too, so they do not block later drafts.
     */
    fun approve(id: String): Boolean
    fun reject(id: String): Boolean
    /** A run that used the trial addition has ended: [good] says this run counts as done ([LearnGate]); according to [AppKnowledgeTrial.next] it becomes official, is kept or is archived. */
    fun recordTrial(appName: String, good: Boolean): AppKnowledgeDraft?
    fun notes(): Map<String, LearnedNote>

    /** The addition currently injected for this app. */
    fun inUse(appName: String): AppKnowledgeDraft? = AppKnowledgeTrial.inUse(all(), appName)
}

/** How a trial result changes the stage; same as personal skills: one that went smoothly becomes official, one learned from a lesson is archived only after two bad results in a row, anything else is archived after one bad result. */
object AppKnowledgeTrial {
    const val LESSON_BAD_STREAK = 2

    fun next(d: AppKnowledgeDraft, good: Boolean): AppKnowledgeDraft {
        val outcomes = d.trialOutcomes + good
        val stage = when {
            good -> AppKnowledgeStage.Verified
            !d.lesson -> AppKnowledgeStage.Archived
            outcomes.size >= LESSON_BAD_STREAK && outcomes.takeLast(LESSON_BAD_STREAK).none { it } -> AppKnowledgeStage.Archived
            else -> AppKnowledgeStage.Trial
        }
        return d.copy(stage = stage, trialOutcomes = outcomes)
    }

    /** The one injected for [appName] in [rows]: on trial or verified, and not temporarily replaced by a revision on trial. */
    fun inUse(rows: List<AppKnowledgeDraft>, appName: String): AppKnowledgeDraft? {
        val app = rows.filter { it.appName == appName }
        val shadowed = app.filter { it.stage == AppKnowledgeStage.Trial }.mapNotNull { it.revises }.toSet()
        return app.firstOrNull { (it.stage == AppKnowledgeStage.Trial || it.stage == AppKnowledgeStage.Verified) && it.id !in shadowed }
    }
}

/** A run to look at when drafting: [end] and [outcome] are its end state and the outcome judged after the answer was handed in. */
data class AppRunInput(
    val runId: String, val goal: String, val end: TaskState, val outcome: RunOutcome, val events: List<RunEvent>, val tools: ToolIndex,
)

/**
 * Which kind a run's course in one app belongs to: [Done] went smoothly; [Bumpy] got done but with errors on the way, an unchanged screen or going back and forth;
 * [NotDone] was not done or only partly done. The latter two are the lessons that "let the next time take fewer detours". [wire] is the outcome written to the model in the request.
 */
enum class AppRunKind(val wire: String) { Done("done"), Bumpy("bumpy"), NotDone("not_done") }

/**
 * Writes a run's course in one app as a revision of this app's knowledge addition: asks the model once (no tools), giving it the app's built-in description,
 * the addition in use, the outcome and a condensed action list (with error codes and whether the screen changed), and asks for the full text of the addition after the change; when nothing is worth adding (the most common case) nothing is produced.
 *
 * The addition handed back is accepted as it is; one that contains things like passwords or verification codes is rejected as a whole.
 */
class AppKnowledgeDrafter(private val model: ChatModel) {
    suspend fun draft(run: AppRunInput, app: KnowledgeEntry, builtIn: String?, current: AppKnowledgeDraft?, id: String, atMs: Long): AppKnowledgeDraft? {
        if (app.surface != Surface.Android || app.packages.isEmpty()) return null
        if (Eligibility.interrupted(run.events) != null || run.events.any { it is RunEvent.Replay && it.matched }) return null
        val lines = ActionDigest.of(run.events, run.tools).filter { it.where in app.packages }
        val kind = kind(run.end, run.outcome, lines, run.tools) ?: return null
        // An addition that is already verified: one smooth success mostly says nothing new (and the model would only reply NONE): do not ask
        if (kind == AppRunKind.Done && current?.stage == AppKnowledgeStage.Verified) return null
        val said = when (val end = run.end) {
            is TaskState.Succeeded -> end.answer
            is TaskState.Failed -> end.reason
            else -> return null
        }
        val existing = current?.let { facts(it.markdown) }
        val request = Prompts.fill(INPUT, mapOf(
            "app" to app.display + " (" + app.packages.joinToString(", ") + ")",
            "outcome" to kind.wire,
            "goal" to run.goal,
            "said" to said,
            "built_in" to builtIn.orEmpty(),
            "current" to existing.orEmpty(),
            "actions" to ActionDigest.render(lines),
        ))
        val reply = try {
            model.complete(PROMPT, listOf(Message(Role.User, listOf(Part.Text(request)), Author.Aira)), emptyList())
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { return null }
        val raw = SkillDrafter.stripFence(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
        if (raw.isEmpty() || raw.equals(NOTHING, ignoreCase = true)) return null
        if (!valid(raw, run.tools)) return null
        val facts = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        if (facts == existing) return null
        return AppKnowledgeDraft(id, app.name, app.packages.first(), facts, run.runId, AppKnowledgeStage.Draft, atMs,
            lesson = kind != AppRunKind.Done, revises = current?.id, display = app.display)
    }

    companion object {
        /** On a smooth success, at least this many effective action steps in this app are worth writing up (the same threshold as personal skill drafting). */
        const val MIN_DONE_ACTIONS = Eligibility.MIN_ACTIONS
        /** A lesson needs at least this many steps taken in this app: a run that stops after one or two steps is mostly stuck at the start (not logged in, cannot open) and says nothing about the screens. */
        const val MIN_LESSON_ACTIONS = 3
        /** Actions with an error or an unchanged screen reach this count and it counts as bumpy: one missed tap is common, two suggest the entry or screen is not what was expected. */
        const val BUMPY_MISSES = 2
        /** Going back this many times counts as taking a detour: going back once after reading a detail page is normal, twice mostly means the wrong entry and coming back. */
        const val BUMPY_BACKS = 2
        /** The addition has at most this many lines and characters: when injected it is appended after the description and should not be longer than the description itself. */
        const val MAX_FACTS = 12
        const val MAX_CHARS = 1500
        /** The only word to reply when the model says "nothing worth adding". */
        const val NOTHING = "NONE"

        val PROMPT: String by lazy { Prompts.role("app_knowledge") }
        private val INPUT: String by lazy { Prompts.role("app_knowledge_input") }

        private val TOOL_MENTION = Regex("`([a-z][a-z0-9_]*)`")
        /**
         * The fact lines of an addition: remove the header, headings and blank lines, and prefix lines that do not start with "- ". An older version drafted a whole APP.md,
         * so this also lets it continue to be revised and lets the changed lines be compared.
         */
        fun facts(markdown: String): String = FrontMatter.parse(markdown).second.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .joinToString("\n") { if (it.startsWith("- ")) it else "- " + it.removePrefix("-").removePrefix("*").trim() }

        /** What a run's course in [app] counts as; null when not worth learning (cancelled, undecidable, failed verification, too few actions). */
        fun kind(end: TaskState, outcome: RunOutcome, lines: List<ActionLine>, tools: ToolIndex): AppRunKind? {
            val misses = lines.count { it.error != null || it.changed == false }
            val backs = lines.count { tools.verb(it.tool) == Verb.Back }
            val bumpy = lines.size >= MIN_LESSON_ACTIONS && (misses >= BUMPY_MISSES || backs >= BUMPY_BACKS)
            val notDone = (end is TaskState.Succeeded && (outcome == RunOutcome.Partial || outcome == RunOutcome.NotPossible)) ||
                (end is TaskState.Failed && (end.kind == FailKind.GaveUp || end.kind == FailKind.StepLimit || end.kind == FailKind.TokenLimit))
            return when {
                LearnGate.done(end, outcome) -> when {
                    bumpy -> AppRunKind.Bumpy
                    lines.count { it.error == null } >= MIN_DONE_ACTIONS -> AppRunKind.Done
                    else -> null
                }
                notDone && lines.size >= MIN_LESSON_ACTIONS -> AppRunKind.NotDone
                else -> null
            }
        }

        /** Among the apps used on the phone this time, those that have a knowledge entry (in order of use, once each). Apps without an entry have nowhere to attach an addition and are not learned. */
        fun touched(events: List<RunEvent>, tools: ToolIndex, knowledge: KnowledgeStore): List<KnowledgeEntry> =
            ActionDigest.of(events, tools).mapNotNull { it.where }.distinct()
                .mapNotNull { knowledge.byPackage(it)?.takeIf { e -> e.surface == Surface.Android } }.distinctBy { it.name }

        /** Only fact lines starting with "- ", with the count and length within limits, no unregistered tool names, and no hit from the sensitive filter. */
        private fun valid(facts: String, tools: ToolIndex): Boolean {
            val lines = facts.lines().filter { it.isNotBlank() }
            return lines.isNotEmpty() && lines.size <= MAX_FACTS && facts.length <= MAX_CHARS &&
                lines.all { it.startsWith("- ") && it.length > 4 } &&
                TOOL_MENTION.findAll(facts).all { it.groupValues[1] in tools.names } &&
                SensitiveFilter.hit(facts) == null
        }
    }
}
