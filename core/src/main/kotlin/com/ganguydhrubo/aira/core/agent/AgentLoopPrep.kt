package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.screen.observation.PlaceKind
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.learn.knowledge.ChannelAdvisor
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeEntry
import com.ganguydhrubo.aira.core.learn.memory.MemoryContext
import com.ganguydhrubo.aira.core.learn.memory.ProfileContext
import com.ganguydhrubo.aira.core.learn.knowledge.toolsNote
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.proactive.ObservedContext
import com.ganguydhrubo.aira.core.run.record.Redactor
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.RunInbox
import com.ganguydhrubo.aira.core.learn.replay.RouteAnchors
import com.ganguydhrubo.aira.core.screen.map.ScreenMapRender
import com.ganguydhrubo.aira.core.screen.uistate.interfaces
import kotlinx.coroutines.CancellationException
import com.ganguydhrubo.aira.core.general.HISTORY_READ
import com.ganguydhrubo.aira.core.general.VIEW_USER_SCREEN
import com.ganguydhrubo.aira.core.agent.AgentLoop.LoopHistory
import com.ganguydhrubo.aira.core.agent.AgentLoop.LoopOpening
import com.ganguydhrubo.aira.core.agent.AgentLoop.Companion.STEER_MARKER

// Agent loop: opening and history preparation, knowledge injection, runtime state and interjection assembly
internal suspend fun AgentLoop.prepareOpening(raw: String, rawPrior: List<Turn>): LoopOpening {
    // The screen the user sent: this sentence gets it in full (the words, screenshot, details), and those in earlier turns are collapsed to one line; below all use the converted sentence
    val shots = UserScreenTurns(userScreens, zone, tools.seesImages, canAskVision = !tools.seesImages && tools.vision != null && tools.definitions().any { it.name == VIEW_USER_SCREEN },
        image = { tools.modelImage(it, null) }, seen = tools::noteUserScreen).also { screens = it }
    user.answerText = shots::asText
    val opening = shots.render(raw)
    val task = opening?.said ?: raw
    taskText = task
    latestWords = ownWords(raw, opening)
    val priorTurns = shots.collapse(rawPrior)
    // The turn of a notification reminder has no words from the user and does not count in "what the user said in earlier turns"
    earlierGoals = priorTurns.filterNot(NoticeTurn::isNotice).map { it.userText }
    val context = Conversation.context(priorTurns)
    // Only "the user explicitly confirmed in the previous turn + the assistant suggested/asked in the turn before that" can be quoted across turns by memory_save; earlier turns and the assistant's original text are not accepted.
    val confirmation = rawPrior.lastOrNull()
    val proposal = rawPrior.dropLast(1).lastOrNull()
    // When the conversation has a notification reminder (third-party text) this exception is not opened: that reminder turn itself ended with a question, and the user replying "OK" cannot be grounds for quoting the notification content.
    // It looks at all the saved turns: even several turns after the reminder, the assistant's answer may still paraphrase the notification.
    // It is also not opened when this task carries the part "obtained from notifications": the previous turn's suggestion may have been made from that part, and the user replying "OK"
    // cannot turn what is in it into a "said by the user" memory. What the user said explicitly (in this turn's original words) can still be remembered as usual.
    if (confirmation != null && proposal != null && !NoticeTurn.tainted(rawPrior) && observed == null) {
        utterances?.addPreviousConfirmation(UserWords.said(confirmation.userText, tools), proposal.outcome, proposal.status)
    }
    utterances?.add(UserWords.said(opening?.words ?: raw, tools))
    // The memory block: after the conversation context and before the task original text; the entries used are recorded by code
    usedMemory = emptyList()
    // If the memory file could not be read last time (the key store was briefly unavailable) read it once more; if it still cannot be read, this time carries no memory
    // The product path uses Auto: when the total memory fits, all of it is injected (nothing missed by retrieval), and only when it does not fit does it fall back to retrieval
    val block = memory?.takeIf { it.reloadIfNeeded() }?.let {
        MemoryContext.build(it.items.value, task, priorTurns.lastOrNull()?.userText, tools.legacy::rewrite,
            mode = MemoryContext.Mode.Auto)
    }
    if (block?.message != null) {
        usedMemory = block.usedIds
        memory?.markUsed(block.usedIds)
        emit(RunEvent.MemoryUsed(now(), block.usedIds))
    }
    return LoopOpening(task, priorTurns, opening, context, block?.message)
}

internal suspend fun AgentLoop.prepareHistory(opening: LoopOpening): LoopHistory {
    val installed = try { installedApps() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
    val labels = installed.toMap()
    val matched = knowledge?.matchTask(opening.task, Int.MAX_VALUE, installed).orEmpty()
    stages?.prepare(latestWords, installed, matched)
    val index = if (skills != null && recommendSkills) GuideRecommender.index(skills, opening.task) else null
    val start = ctx.start(
        opening.task, priorTurns = opening.context?.let { (it.parts.single() as Part.Text).text }?.let { prior ->
            // Say one sentence when things read in earlier turns can be looked up (only in turns with a recorded run, and when history_read is offered)
            if (tools.definitions().any { it.name == HISTORY_READ }) Feedback.format("history_hint", "turns" to prior) else prior
        },
        memory = listOfNotNull(ProfileContext.render(profileSnapshot), opening.memoryMessage).takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
        observed = observed,
        deskNote = deskNote,
        channel = if (knowledge != null) channelLine(matched) else null,
        knowledge = matched, knowledgeNote = toolsNote(tools.scriptsOffered()), withLinks = flags.deepLinks,
        skillsIndex = index,
        taskImages = opening.screen?.images.orEmpty(), screens = opening.screen?.details.orEmpty(),
    )
    val history = start.messages.toMutableList()
    // Carried the part "obtained from notifications": make a note (only the length). Counts once given, whether or not it finally fit
    observed?.let { emit(RunEvent.State(now(), ObservedContext.RUN_STATE, it.length.toString())) }
    start.knowledge.filter { it.trial }.forEach { emit(RunEvent.State(now(), "knowledge_trial_used", it.name)) }
    // Links are given only when open_link is available, and only the ones really given to the model are let through
    if (flags.deepLinks) start.knowledge.forEach { if (it.links.isNotEmpty()) tools.allowLinks(it.links) }
    return LoopHistory(history, labels)
}

/** Reference material of the foreground App/site is added to the history (deterministic, not guessed by keywords); skills were all listed at the start so they are not added here. An App with screen maps then gets a page structure section after APP.md. */
internal suspend fun AgentLoop.injectKnowledge(history: MutableList<Message>, e: KnowledgeEntry?, pkg: String?) {
    ctx.knowledge(e, toolsNote(tools.scriptsOffered()), flags.deepLinks)?.let { m ->
        if (flags.deepLinks && e!!.links.isNotEmpty()) tools.allowLinks(e.links)
        history += m
        if (e?.trial == true) emit(RunEvent.State(now(), "knowledge_trial_used", e.name))
    }
    // The screen map is tried only once: de-duplication comes first, and when not wired, already tried or no map, the screen is no longer read and the disk no longer read
    if (pkg == null || screenMaps == null || !ctx.firstScreenMapAttempt(pkg)) return
    val graph = screenMaps.load(pkg)
    if (graph == null || graph.nodes.isEmpty()) return
    val skeleton = tools.interfaces.peek()?.let { s -> RouteAnchors.texts(s).toSet() }
    ScreenMapRender.renderMapFor(graph, skeleton)?.let { map ->
        history += ctx.screenMap(pkg, map)
    }
}

/**
 * The runtime state of this step is appended to the end of this step's last message (the one not yet sent), and is clipped and folded together with this step;
 * messages already sent are never changed, so the request prefix only grows step by step and never changes. When the last one is an assistant message (which does not happen in the normal flow) one more is appended separately.
 * The version on the web is read from the version the browser's current tab actually uses.
 */
internal suspend fun AgentLoop.appendRuntimeState(history: MutableList<Message>, place: Place?, labels: Map<String, String>, step: Int, pending: String?) {
    val mode = if (place?.kind == PlaceKind.Site) tools.placeMode() else null
    val state = ctx.runtimeState(place, place?.name?.let(labels::get), mode, step, maxSteps, now(), latestWords,
        listOfNotNull(pending, stages?.hint()).takeIf { it.isNotEmpty() }?.joinToString("\n"))
    val last = history.lastOrNull()
    if (last == null || last.role == Role.Assistant) history += Message(Role.User, listOf(state), Author.Aira)
    else history[history.lastIndex] = last.copy(parts = last.parts + state)
}

/**
 * The words the user typed this time in this sentence: the screen note, the browser page note, the quoted part and the attachment lines are removed in turn (see [UserWords.typed]; all are removed when several are carried),
 * and when none exist it is the original words; empty when only a screen was sent, only a part was quoted, only text was selected, or only an attachment was carried.
 * The sentence given to the model carries a fixed English note and the interjection marker, and may be followed by the runtime state, so it cannot be used to judge the language the user uses.
 */
internal fun AgentLoop.ownWords(raw: String, shown: UserScreenTurns.Rendered?): String = UserWords.typed(shown?.words ?: raw, tools)

internal suspend fun AgentLoop.channelLine(matched: List<KnowledgeEntry>): String? {
    val facts = channelFacts ?: return null
    val f = try { facts() } catch (e: CancellationException) { throw e } catch (e: Exception) { return null }
    return ChannelAdvisor.line(matched, tools.skillCatalog, f)
}

/**
 * An interjection is an independent real user line; it is appended only between two steps and never rewrites messages already sent to the model.
 * An interjection that carries the user's screen at that moment is converted like the opening words: that sentence together with the screenshot, followed by the screen's details.
 */
internal suspend fun AgentLoop.appendSteers(history: MutableList<Message>, inbox: RunInbox?): Boolean =
    appendSteers(history, inbox?.takeSteers().orEmpty())

internal suspend fun AgentLoop.appendSteers(history: MutableList<Message>, updates: List<RunInbox.UserSteer>): Boolean {
    updates.forEach { update ->
        val shown = screens?.render(update.text)
        val words = ownWords(update.text, shown)
        if (words.isNotBlank()) latestWords = words
        history += Message(Role.User, listOf(Part.Text("$STEER_MARKER\n${shown?.said ?: update.text}")) + shown?.images.orEmpty(), Author.User)
        shown?.details?.forEach { (source, body) -> history += ctx.userScreen(source, body) }
        utterances?.add(UserWords.said(shown?.words ?: update.text, tools))
        emit(RunEvent.State(now(), "steer_received", RunEvent.clip(Redactor.text(update.messageId))))
    }
    return updates.isNotEmpty()
}
