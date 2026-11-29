package com.ganguydhrubo.aira.core.learn.teach

import com.ganguydhrubo.aira.core.learn.knowledge.FrontMatter
import com.ganguydhrubo.aira.core.learn.memory.SensitiveFilter
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.learn.skills.PersonalSkill
import com.ganguydhrubo.aira.core.learn.skills.PersonalSkills
import com.ganguydhrubo.aira.core.learn.skills.SkillDrafter
import com.ganguydhrubo.aira.core.learn.skills.SkillStatus
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One manual demonstration. Events are accepted only in [TeachPhase.Recording].
 * [Ready] means the user has read the explanation and has not yet tapped "Start demonstration".
 */
@Serializable
enum class TeachPhase {
    Idle, Ready, Recording, Paused, Reviewing, Drafting, Interrupted, Saved;

    /** Watching the user's actions, or will keep watching after a pause. Do not start another task now. */
    fun blocksTasks(): Boolean = this == Recording || this == Paused

    fun collects(): Boolean = this == Recording
}

enum class TeachEventKind { Click, LongClick, Text, Scroll, Window }

@Serializable
enum class TeachKind { Click, LongClick, Type, Scroll, Window }

/**
 * A copy taken on the spot from the accessibility callback. [text] is used only in memory to judge whether it is sensitive, and is not saved in the steps.
 * [displayId] 0 is the user's main screen.
 */
data class TeachObservation(
    val atMs: Long,
    val kind: TeachEventKind,
    val packageName: String?,
    val className: String?,
    val title: String?,
    val text: String?,
    val description: String?,
    val viewId: String?,
    val password: Boolean,
    val displayId: Int,
)

@Serializable
data class TeachStep(
    val id: Int,
    val atMs: Long,
    val packageName: String?,
    val window: String?,
    val kind: TeachKind,
    val nodeName: String?,
    val viewId: String?,
    val insufficient: Boolean,
    val sensitiveOmitted: Boolean,
    val needsClarification: Boolean,
    val correction: String? = null,
    val explanation: String? = null,
)

@Serializable
data class TeachSession(
    val id: String,
    val goal: String,
    val phase: TeachPhase,
    val steps: List<TeachStep> = emptyList(),
    val truncated: Boolean = false,
    val draftId: String? = null,
    val updatedAt: Long = 0L,
    /** The skill name shown to the user after it is accepted. Old sessions do not have this field. */
    val acceptedName: String? = null,
    /** Whether the body was written by the model when organised (false means organised by this device's rules); old sessions do not have this field. */
    val byModel: Boolean? = null,
) {
    fun step(id: Int): TeachStep? = steps.find { it.id == id }
}

/** The user's main screen. Other screens (tasks on a virtual display) are not recorded. */
const val TEACH_MAIN_DISPLAY = 0

private const val MAX_STEPS = 24
private const val CLICK_DEDUP_MS = 400L
private const val SCROLL_MERGE_MS = 1_000L
private const val TYPE_MERGE_MS = 2_000L
private const val WINDOW_MERGE_MS = 800L
private val GENERIC_CLASS = setOf(
    "FrameLayout", "LinearLayout", "RelativeLayout", "View", "ViewGroup", "DecorView", "PopupDecorView",
)

/** Whether the goal can be used as the subject of a demonstration. Sensitive content is refused outright and not written to disk. */
fun teachGoalAccepted(goal: String): Boolean {
    val t = goal.trim()
    return t.isNotEmpty() && t.length <= 200 && SensitiveFilter.hit(t) == null
}

object TeachTrace {
    /**
     * Not collecting, not the main screen, Aira's own interface, or no package name: returned as it is, no step added.
     */
    fun reduce(session: TeachSession, event: TeachObservation, ownPackage: String): TeachSession {
        if (!session.phase.collects()) return session
        if (event.displayId != TEACH_MAIN_DISPLAY) return session
        val pkg = event.packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return session
        if (pkg == ownPackage) return session
        val safe = if (event.password) {
            event.copy(className = null, title = null, text = null, description = null, viewId = null)
        } else event
        val built = build(session, safe, pkg) ?: return session
        val last = session.steps.lastOrNull()
        if (last != null && merge(last, built, event.atMs)) {
            val merged = last.copy(
                atMs = event.atMs,
                nodeName = last.nodeName ?: built.nodeName,
                viewId = last.viewId ?: built.viewId,
                window = last.window ?: built.window,
                sensitiveOmitted = last.sensitiveOmitted || built.sensitiveOmitted,
                insufficient = if (last.nodeName == null && last.viewId == null) built.insufficient else last.insufficient,
                needsClarification = if (last.nodeName == null && last.viewId == null) built.needsClarification else last.needsClarification,
            )
            return session.copy(steps = session.steps.dropLast(1) + merged, updatedAt = event.atMs)
        }
        if (session.steps.size >= MAX_STEPS) return session.copy(truncated = true, updatedAt = event.atMs)
        return session.copy(steps = session.steps + built, updatedAt = event.atMs)
    }

    fun remove(session: TeachSession, id: Int): TeachSession =
        session.copy(steps = session.steps.filterNot { it.id == id })

    /** An old version may have stored the content of events already marked sensitive as a node label or window. */
    fun redactStored(session: TeachSession): TeachSession = session.copy(steps = session.steps.map { step ->
        if (!step.sensitiveOmitted) step else {
            val insufficient = step.kind != TeachKind.Scroll
            step.copy(window = null, nodeName = null, viewId = null,
                insufficient = insufficient, needsClarification = insufficient)
        }
    })

    /** If a correction or explanation has sensitive content it is not changed and not written to disk. Blank means removing it. */
    fun annotate(session: TeachSession, id: Int, correction: String?, explanation: String?): TeachEdit {
        val step = session.step(id) ?: return TeachEdit.Missing
        val nextCorrection = cleanNote(correction)
        val nextExplanation = cleanNote(explanation)
        if (nextCorrection is Note.Secret || nextExplanation is Note.Secret) return TeachEdit.Secret
        val updated = step.copy(
            correction = (nextCorrection as? Note.Ok)?.text,
            explanation = (nextExplanation as? Note.Ok)?.text,
        )
        return TeachEdit.Ok(session.copy(steps = session.steps.map { if (it.id == id) updated else it }))
    }

    private fun build(session: TeachSession, event: TeachObservation, pkg: String): TeachStep? {
        val kind = when (event.kind) {
            TeachEventKind.Click -> TeachKind.Click
            TeachEventKind.LongClick -> TeachKind.LongClick
            TeachEventKind.Text -> TeachKind.Type
            TeachEventKind.Scroll -> TeachKind.Scroll
            TeachEventKind.Window -> TeachKind.Window
        }
        val typedSecret = event.text?.takeIf {
            kind == TeachKind.Type && SensitiveFilter.hit(it) != null
        }
        val window = keep(event.title, typedSecret) ?: keep(specificClass(event.className), typedSecret)
        val name = when (kind) {
            TeachKind.Type -> keep(event.description, typedSecret ?: event.text)
            TeachKind.Window -> null
            else -> keep(event.description, typedSecret) ?: keep(event.text, typedSecret)
        }
        val scrub = if (kind == TeachKind.Type) typedSecret ?: event.text else typedSecret
        val viewId = keep(event.viewId?.substringAfterLast('/'), scrub)
        val sensitive = event.password || typedSecret != null ||
            (event.text != null && kind != TeachKind.Type && SensitiveFilter.hit(event.text) != null && name == null)
        val insufficient = when (kind) {
            TeachKind.Click, TeachKind.LongClick, TeachKind.Type -> name == null && viewId == null
            TeachKind.Window -> window == null
            TeachKind.Scroll -> false
        }
        val clarify = insufficient
        return TeachStep(
            id = (session.steps.maxOfOrNull { it.id } ?: 0) + 1,
            atMs = event.atMs,
            packageName = pkg,
            window = window,
            kind = kind,
            nodeName = name,
            viewId = viewId,
            insufficient = insufficient,
            sensitiveOmitted = sensitive,
            needsClarification = clarify,
        )
    }

    private fun merge(last: TeachStep, next: TeachStep, atMs: Long): Boolean {
        if (last.kind != next.kind || last.packageName != next.packageName) return false
        val gap = atMs - last.atMs
        return when (last.kind) {
            TeachKind.Scroll -> gap in 0..SCROLL_MERGE_MS && last.window == next.window
            TeachKind.Type -> gap in 0..TYPE_MERGE_MS && sameField(last, next)
            TeachKind.Click, TeachKind.LongClick -> gap in 0..CLICK_DEDUP_MS && sameField(last, next)
            TeachKind.Window -> gap in 0..WINDOW_MERGE_MS && last.window == next.window
        }
    }

    private fun sameField(a: TeachStep, b: TeachStep): Boolean =
        a.viewId == b.viewId && a.nodeName == b.nodeName
}

sealed interface TeachEdit {
    data class Ok(val session: TeachSession) : TeachEdit
    data object Secret : TeachEdit
    data object Missing : TeachEdit
}

private sealed interface Note {
    data class Ok(val text: String?) : Note
    data object Secret : Note
}

private fun cleanNote(raw: String?): Note {
    val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return Note.Ok(null)
    if (SensitiveFilter.hit(t) != null) return Note.Secret
    return Note.Ok(t.take(200))
}

private fun keep(value: String?, secret: String?): String? {
    val v = value?.trim()?.replace('\n', ' ')?.take(80)?.takeIf { it.isNotEmpty() } ?: return null
    if (secret != null && secret.length >= 4 && secret in v) return null
    if (SensitiveFilter.hit(v) != null) return null
    return v
}

private fun specificClass(className: String?): String? {
    val simple = className?.substringAfterLast('.')?.takeIf { it.isNotEmpty() } ?: return null
    if (simple in GENERIC_CLASS) return null
    return simple
}

/** One sentence for the model and the draft, without the original typed text and without coordinates. */
fun teachLine(step: TeachStep): String {
    val where = listOfNotNull(step.window, step.packageName).joinToString(" · ").ifBlank { "unknown screen" }
    val target = step.nodeName ?: step.viewId
    val observed = when (step.kind) {
        TeachKind.Click -> if (target != null) "Clicked \"$target\"" else "Clicked once, no reliable UI node"
        TeachKind.LongClick -> if (target != null) "Long-pressed \"$target\"" else "Long-pressed once, no reliable UI node"
        TeachKind.Type -> when {
            step.sensitiveOmitted -> "Typed content in a protected input (not saved)"
            target != null -> "Typed text in \"$target\" (text not saved)"
            else -> "Typed text in an unnamed input (text not saved)"
        }
        TeachKind.Scroll -> "Scrolled"
        TeachKind.Window -> if (step.window != null) "Switched to \"${step.window}\"" else "Switched screens, no reliable window information"
    }
    val place = if (step.kind == TeachKind.Window) step.packageName.orEmpty() else where
    return buildString {
        append("[Observed] ").append(observed)
        if (place.isNotBlank() && step.kind != TeachKind.Window) append(" (").append(place).append(")")
        if (step.kind == TeachKind.Window && place.isNotBlank()) append(" (").append(place).append(")")
        if (step.insufficient) append(". Not enough information, cannot be written as a coordinate operation")
        step.correction?.let { append(". [You changed it to] ").append(it) }
        step.explanation?.let { append(". [You explained] ").append(it) }
    }
}

object TeachSkill {
    const val SOURCE = "demonstrated"
    const val PREFIX = "teach:"
    const val NOT_TRIAL_RUN = "Aira has not replayed this successfully yet."
    const val NOT_ABSENT = "An entrance that was not used in this demonstration must not be taken as proof that it does not exist."
    const val STOP_IF_UNMATCHED = "When the current screen does not show the entrance or preconditions written above, stop applying this skill and go back to normal viewing and asking."
    /** Added before the body when the model reads a demonstrated skill that is on trial. */
    const val USE_NOTE =
        "[Demonstrated, not trial-run. Aira has not successfully replayed this. " +
            "Apply it only when the current screen matches the entrance and preconditions written below. " +
            "If they do not match, stop using this skill and explore or ask. " +
            "An entrance that was not used in the demonstration is not evidence that it does not exist.]"
    const val INDEX_NOTE = "[demonstrated, not trial-run; stop if the screen does not match] "

    fun sessionId(learnedFrom: String?): String? =
        learnedFrom?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { ID.matches(it) }

    fun isDemonstrated(skill: PersonalSkill): Boolean {
        if (skill.source == SOURCE) return true
        return FrontMatter.parse(skill.markdown).first["source"] == SOURCE
    }

    /** The trace is deleted at the end of review only when the source is a demonstration and the trace id matches. No other skill touches it. */
    fun retiresTrace(skill: PersonalSkill, traceId: String): Boolean =
        isDemonstrated(skill) && sessionId(skill.learnedFrom) == traceId

    val ID = Regex("[a-f0-9]{32}")
}

/**
 * While collecting or paused there must be a visible control that does not depend on the notification permission, on which one can pause or end.
 * If the control cannot be added, it cannot start; if the control disappears midway, collection stops.
 */
object TeachWatch {
    fun allowsCollecting(controlVisible: Boolean): Boolean = controlVisible

    fun afterControlLost(phase: TeachPhase): TeachPhase = when (phase) {
        TeachPhase.Recording, TeachPhase.Paused -> TeachPhase.Interrupted
        else -> phase
    }
}

/** A de-identified summary sent to the model, or a draft assembled directly on this device. */
object TeachDraft {
    /** The assembled skill, and whether it was written by the model (if not, it was organised by this device's rules). */
    data class Result(val skill: PersonalSkill, val byModel: Boolean)

    fun request(session: TeachSession, route: TeachRoute): String = buildString {
        appendLine("Goal: ${plain(session.goal)}")
        appendLine("This is the route of one manual demonstration after folding. Actions that only exist because a human was doing it (going to the home screen, looking for an icon, opening the browser) have been omitted.")
        route.apps.forEach { app ->
            appendLine("App: ${app.label} (${app.packageName})${if (app.browser) ", the default browser of this phone" else ""}")
        }
        if (route.folded.isNotEmpty()) appendLine("Already omitted because Aira can open things directly: ${route.folded.joinToString("; ")}")
        appendLine("Rules for organising:")
        appendLine("- Going to the home screen, looking for an icon and opening an app is only what a human does: Aira opens the app directly, so do not write the home screen or icons.")
        appendLine("- Opening the browser, tapping the address bar, typing, tapping search: write it as \"open <link> directly\" or \"search on <site>\"; the link and keywords come from the request when it is used, and were not saved in the demonstration.")
        appendLine("- Tapping an input box, typing, submitting: combine into one step \"type <content> and submit\".")
        appendLine("- Write only the entrances, specific buttons, options, criteria and stop conditions that really decide the result; do not write waiting, repeated scrolling or pointless going back.")
        appendLine("The typed text was not saved. Do not invent coordinates, passwords, verification codes or payment content.")
        appendLine("Every step comes from the same demonstration. The only sources are what was observed, what you changed it to and what you explained. An entrance that was not written cannot be inferred not to exist.")
        if (session.truncated) appendLine("There are many steps; only the first ${session.steps.size} were kept.")
        route.steps.forEachIndexed { i, step -> appendLine("${i + 1}. ${step.text}") }
        if (session.steps.none { it.needsClarification }) appendLine("There are no steps that need the user to explain further.")
    }

    fun assemble(session: TeachSession, route: TeachRoute, name: String): String {
        val apps = route.apps.map { it.packageName }.distinct().take(8).joinToString(", ") { "\"$it\"" }
        val explained = session.steps.mapNotNull { it.explanation }
        val body = buildString {
            appendLine("## Entry")
            appendLine("Applies to: ${plain(session.goal)}")
            val first = route.apps.firstOrNull()
            if (first != null) appendLine("Aira opens ${first.label} (${first.packageName}) directly. Treat only the screens that really appeared this time as preconditions.")
            else appendLine("No usable app entrance was left this time. Treat only the screens that really appeared this time as preconditions.")
            explained.forEach { appendLine("[You explained] $it") }
            appendLine("There are only three kinds of sources: observed, explained by you, and marked as a guess. This one was assembled on this device from the demonstrated route, with no further guesses.")
            appendLine("## Steps")
            if (route.steps.isEmpty()) appendLine("(No steps to show were left)")
            route.steps.forEachIndexed { i, step -> appendLine("${i + 1}. ${step.text}") }
            appendLine("These are entrance clues and an operating strategy, not a coordinate macro.")
            appendLine(TeachSkill.NOT_ABSENT)
            appendLine("## Common mistakes")
            val thin = session.steps.filter { it.insufficient }
            if (thin.isEmpty()) appendLine("All the steps left this time have a screen name or a window.")
            else appendLine("${thin.size} steps lack information and cannot be rewritten as a tap at some coordinate.")
            if (session.truncated) appendLine("The later operations were not kept one by one.")
            appendLine(TeachSkill.NOT_ABSENT)
            appendLine("## Done when (proof)")
            val last = session.steps.lastOrNull()
            if (last != null) appendLine("[Observed] At the end of the demonstration it stayed on ${last.packageName.orEmpty()} ${last.window.orEmpty()}.")
            appendLine(TeachSkill.NOT_TRIAL_RUN)
            appendLine("## When to stop and hand over")
            appendLine(TeachSkill.STOP_IF_UNMATCHED)
            appendLine("Stop and hand over to the user when payment, sending or placing an order is involved.")
        }
        val md = buildString {
            appendLine("---")
            appendLine("name: $name")
            appendLine("display: ${yaml(session.goal.ifBlank { "Demonstration" }.take(24))}")
            appendLine("description: ${yaml(session.goal.ifBlank { "Entrances and ways of doing recorded from one manual demonstration" }.take(80))}")
            appendLine("apps: [$apps]")
            appendLine("aliases: []")
            appendLine("source: ${TeachSkill.SOURCE}")
            appendLine("learned_from: ${TeachSkill.PREFIX}${session.id}")
            appendLine("---")
            append(body.trim())
        }
        return ensureCaveats(md)
    }

    /** The model draft also gets these three sentences, and the source is forced, to avoid writing an entrance that was not used as non-existent or claiming a successful trial run. */
    fun ensureCaveats(md: String): String {
        var text = md
        if (TeachSkill.NOT_ABSENT !in text) text = insertBefore(text, "Done when", TeachSkill.NOT_ABSENT)
        if (TeachSkill.NOT_TRIAL_RUN !in text) text = insertBefore(text, "When to stop and hand over", TeachSkill.NOT_TRIAL_RUN)
        if (TeachSkill.STOP_IF_UNMATCHED !in text) text = text.trimEnd() + "\n" + TeachSkill.STOP_IF_UNMATCHED
        return text
    }

    /** A model draft that claims a successful trial run or replay. */
    private val TRIAL_CLAIM = Regex(
        "\\b(?:trial[- ]run|test[- ]run|replay(?:ed)?)\\s+(?:was\\s+|has\\s+been\\s+)?(?:a\\s+)?succe(?:ss|ssful|eded|ssfully)\\b|" +
            "\\b(?:successful|successfully)\\s+(?:trial[- ]run|test[- ]run|replay(?:ed)?)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun acceptsModel(md: String): Boolean {
        if (TRIAL_CLAIM.containsMatchIn(md) && TeachSkill.NOT_TRIAL_RUN !in md) return false
        if (SensitiveFilter.hit(md) != null) return false
        return true
    }

    /**
     * With a model, the de-identified summary is first handed to it; when the draft is unusable or there is no model, the one organised on this device is used.
     * The returned skill is always awaiting confirmation and marked as coming from a demonstration; [Result.byModel] says whether the body was written by the model this time.
     */
    suspend fun draft(
        session: TeachSession,
        route: TeachRoute,
        model: ChatModel?,
        toolNames: Set<String>,
        scriptTool: String?,
        runnableScripts: Set<String>,
        nameTaken: (String) -> Boolean,
        nowMs: Long,
    ): Result? {
        if (route.steps.none { it.kind != null } || !teachGoalAccepted(session.goal)) return null
        val fromModel = model?.let { ask(it, session, route) }?.let { raw ->
            val body = PersonalSkills.withoutField(SkillDrafter.stripFence(raw), "updates")
            // The trial-run claim must be checked on the model's original draft: if the source note is added first and then checked, that sentence is covered over and can never be detected.
            if (!acceptsModel(body)) return@let null
            val caveated = ensureCaveats(body)
            caveated.takeIf { SkillDrafter.validate(caveated, toolNames, scriptTool, runnableScripts) == null }
        }
        val base = fromModel ?: assemble(session, route, "placeholder")
        val useModel = fromModel != null && SkillDrafter.validate(base, toolNames, scriptTool, runnableScripts) == null
        val md0 = if (useModel) base else assemble(session, route, "placeholder")
        if (SkillDrafter.validate(md0, toolNames, scriptTool, runnableScripts) != null) return null
        val name = freshName(session.id, nameTaken)
        val md = PersonalSkills.withField(
            PersonalSkills.withField(PersonalSkills.withName(md0, name), "source", TeachSkill.SOURCE),
            "learned_from", TeachSkill.PREFIX + session.id,
        )
        if (SkillDrafter.validate(md, toolNames, scriptTool, runnableScripts) != null) return null
        return Result(
            skill = PersonalSkill(
                name = name,
                markdown = md,
                status = SkillStatus.pending,
                learnedFrom = TeachSkill.PREFIX + session.id,
                replacesDraftOf = null,
                createdAt = nowMs,
                outcomes = emptyList(),
                source = TeachSkill.SOURCE,
            ),
            byModel = useModel,
        )
    }

    private suspend fun ask(model: ChatModel, session: TeachSession, route: TeachRoute): String? = try {
        val reply = model.complete(
            Prompts.role("teach_skill"),
            listOf(Message(Role.User, listOf(Part.Text(request(session, route))), Author.Aira)),
            emptyList(),
        )
        reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim().takeIf { it.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun freshName(id: String, taken: (String) -> Boolean): String {
        val stem = "demo-" + id.take(8)
        if (!taken(stem)) return stem
        var n = 2
        while (taken("$stem-$n") && n < 50) n++
        return "$stem-$n"
    }

    private fun insertBefore(md: String, headingPrefix: String, line: String): String {
        val lines = md.replace("\r\n", "\n").split("\n").toMutableList()
        val at = lines.indexOfFirst { it.trimStart().startsWith("## $headingPrefix") || it.trimStart().startsWith("##$headingPrefix") }
        if (at < 0) return md.trimEnd() + "\n" + line
        lines.add(at, line)
        return lines.joinToString("\n")
    }
}

private fun plain(s: String) = s.replace('`', '\'').replace(Regex("\\s+"), " ").trim()

private fun yaml(s: String) = "\"" + plain(s).replace("\\", "\\\\").replace("\"", "'") + "\""

object TeachCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(session: TeachSession): String = json.encodeToString(TeachSession.serializer(), session)
    fun decode(text: String): TeachSession = json.decodeFromString(TeachSession.serializer(), text)
}

/** Can only be put into the awaiting-confirmation list, never enabled directly. */
object TeachPublish {
    fun toPending(store: PersonalSkills, id: String, skill: PersonalSkill) {
        require(skill.status == SkillStatus.pending) { "demonstrated skill must stay pending" }
        require(TeachSkill.isDemonstrated(skill)) { "not a demonstrated skill" }
        require(TeachSkill.sessionId(skill.learnedFrom) != null) { "missing teach session" }
        store.putPending(id, skill.copy(status = SkillStatus.pending))
    }
}
