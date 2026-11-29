package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.screen.observation.tag
import com.ganguydhrubo.aira.core.action.ActionExecutor
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.learn.replay.ReplayOutcome
import com.ganguydhrubo.aira.core.learn.replay.Replayer
import com.ganguydhrubo.aira.core.learn.replay.Route
import com.ganguydhrubo.aira.core.learn.replay.RouteMatcher
import com.ganguydhrubo.aira.core.screen.map.ScreenMapStore
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.tool.Verb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val REPLAY_SOURCE: String get() = Feedback["replay_source"]
private val REPLAY_SCREEN_HEADER: String get() = Feedback["replay_screen_header"]
private val REPLAY_NO_SCREEN: String get() = Feedback["replay_no_screen"]

/**
 * Experience replay: before the first model call, if there is a suitable route do it first, and when done or not matching hand back to the model; after the task ends the route's counts are updated by the outcome.
 * Problems with routes (matching, reading and writing a route) do not affect the task. [reset] at the start of each task.
 */
internal class RouteReplay(
    private val routes: RouteMatcher,
    private val tools: ToolDispatcher,
    private val gate: suspend () -> Unit,
    /** Show replay progress externally (also the state restored after the gate finishes waiting). */
    private val show: (TaskState.Running) -> Unit,
    private val emit: (RunEvent) -> Unit,
    private val clock: () -> Long,
    /** Screen maps (when present, replay attaches the map to check, and on handing back gives "which screen it landed on + where to go from here"). */
    private val screenMaps: ScreenMapStore? = null,
) {
    /** The routes replayed in this task and their results. */
    private var replayed: Pair<Route, ReplayOutcome>? = null

    fun reset() { replayed = null }

    /** On handing back, the screen is read with the element-reading tool of the most recently operated screen (whichever screen the replayed route landed on is the one read). */
    private val dumpTool: String get() = tools.index.nameOf(Verb.ListElements, tools.surface)!!

    /**
     * Find a route and replay it; if it was replayed, hand the course (which steps were done, where it stopped matching) and a current full screen read to the model, and return the foreground App in the screen read.
     */
    suspend fun run(task: String, history: MutableList<Message>, executor: ActionExecutor, ctx: ContextBuilder, track: StepTrack): Place? {
        val choice = try {
            withContext(Dispatchers.IO) { routes.choose(task) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        val total = choice.route.steps.size
        val graph = choice.route.packages.firstOrNull()?.let { pkg -> screenMaps?.load(pkg) }
        var running = TaskState.Running(0, REPLAY_NOTE, progress = RunProgress.Replay(1, total))
        show(running)
        val replayer = Replayer(
            tools, executor, gate = gate,
            sink = object : RunSink {
                override fun event(e: RunEvent) {
                    emit(e)
                    // When a step matches, show the next step
                    if (e is RunEvent.Replay && e.matched && e.step < e.total) {
                        running = running.copy(progress = RunProgress.Replay(e.step + 1, e.total))
                        show(running)
                    }
                }
                override fun media(mediaId: Int, png: ByteArray) = Unit
            },
            clock = clock,
            graph = graph,
        )
        val out = replayer.run(choice)
        replayed = choice.route to out
        update(choice.route.id) { r ->
            when (out) {
                is ReplayOutcome.Diverged -> {
                    val misses = if (r.missStep == out.done) r.consecutiveMisses + 1 else 1
                    r.copy(consecutiveMisses = misses, missStep = out.done, disabled = r.disabled || misses >= ROUTE_MISSES_TO_DISABLE, lastUsedMs = clock())
                }
                else -> r.copy(lastUsedMs = clock())
            }
        }
        val steps = choice.route.steps
        val doneLines = steps.take(out.done).mapIndexed { i, st -> "${i + 1}. ${Replayer.describe(st, choice.slots)}" }.joinToString("\n")
        val head = when (out) {
            is ReplayOutcome.Completed -> Feedback.format("replay.completed", "total" to steps.size, "steps" to doneLines)
            is ReplayOutcome.Diverged -> {
                val error = out.error?.let { Feedback.format("replay.error_code", "code" to it) }.orEmpty()
                val next = if (out.executed) Feedback.format("replay.diverged_executed", "step" to (out.done + 1), "expected" to out.expected, "seen" to out.seen, "error" to error)
                else Feedback.format("replay.diverged_skipped", "step" to (out.done + 1), "expected" to out.expected, "seen" to out.seen, "error" to error)
                val map = out.screenMap?.let { Feedback.format("replay.screen_map", "map" to it) }.orEmpty()
                Feedback.format("replay.progress", "done" to out.done, "total" to steps.size, "steps" to doneLines.ifEmpty { Feedback["replay.no_steps"] }, "next" to (next + map))
            }
            is ReplayOutcome.StoppedForConfirmation -> Feedback.format("replay.progress", "done" to out.done, "total" to steps.size, "steps" to doneLines.ifEmpty { Feedback["replay.no_steps"] },
                "next" to Feedback.format("replay.stopped", "step" to (out.done + 1), "action" to Replayer.describe(steps[out.done], choice.slots)))
        }
        // The current full screen read: the model takes ids from here and carries on; if it cannot be read, only the explanation is handed over and the task carries on as usual
        val looked = try {
            tools.executeRead(Part.ToolCall("replay_handback", dumpTool, "{}"), 0).takeIf { it.content["ok"] == JsonPrimitive(true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val read = looked?.content
        if (read != null) {
            // The screen read is made into a pair of a tool call and result: clipping and "which screens the model can see" recognise it as a screen-read tool, and the providers' requirement for pairing calls and results is also met
            val id = "replay_handback"
            history += Message(Role.Assistant, listOf(Part.Text(Feedback.format("replay.handback", "head" to head, "note" to REPLAY_SCREEN_HEADER)), Part.ToolCall(id, dumpTool, "{}")), Author.Aira)
            history += Message(Role.Tool, listOf(Part.ToolResult(id, read.toString(), isError = false, looked?.observations.orEmpty().map { it.tag })), Author.Aira)
            // A main model that can see images: on handing back it sees the picture of this moment just as after an action
            tools.imageNow()?.let { (png, shotId) -> history += Message(Role.User, listOf(Part.Text(Feedback["action_frame_note"]), tools.modelImage(png, shotId)), Author.Aira) }
        } else {
            history += ctx.notice(REPLAY_SOURCE, Feedback.format("replay.handback", "head" to head, "note" to REPLAY_NO_SCREEN))
        }
        // The step after handing back counts as a recovery step (given to the main model under the big/small model split)
        track.markRecovery()
        return looked?.place
    }

    /** The replay finished and this run counts as done ([LearnGate], [outcome] is the outcome judged after the answer was handed over): success count +1, consecutive misses cleared. */
    suspend fun noteResult(end: TaskState, outcome: RunOutcome) {
        val (route, out) = replayed ?: return
        if (out !is ReplayOutcome.Completed || !LearnGate.done(end, outcome)) return
        update(route.id) { it.copy(successes = it.successes + 1, consecutiveMisses = 0, missStep = null) }
    }

    private suspend fun update(id: String, change: (Route) -> Route) {
        val store = routes.store
        try {
            // The read-modify-write is done in one go: when another task running in parallel changes this route at the same time, the count is not lost
            withContext(Dispatchers.IO) { store.update(id, change) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A route count that cannot be written does not affect the task
        }
    }

    companion object {
        /** The note for this step in the UI during replay. */
        const val REPLAY_NOTE = "Following the way it was done before"
        /** After the same step fails to match this many times in a row, the route is disabled. */
        const val ROUTE_MISSES_TO_DISABLE = 2
    }
}
