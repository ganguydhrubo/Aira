package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.TaskState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** If the same original words are dispatched again within this time, it counts as a duplicate and returns the first task. */
const val DISPATCH_DEDUPE_MS = 30_000L

/**
 * Executes the front desk's tool calls. All four tools carry the user's original words (words), which first go through [words] (the code checks that this stretch was really said by the user), and are refused if they do not match;
 * what is handed to the background and recorded in the ledger is the whole sentence the stretch sits in, not the fragment the front desk picked out. Cancel recognises only the user's words from this turn.
 * Task ids are recognised only if they are in the [ledger] for tasks dispatched in this conversation. A dispatched task is attached under [conversationId] and handed to [onDispatched] once started or queued. [DeskTools.ASK_OWNER] is handled by the phone adapter itself and is not connected here;
 * any other unknown tool name (including removed lookup tools) always returns unsupported.
 */
class DeskToolExecutor(
    private val tasks: DeskTaskPort,
    private val ledger: DeskLedger,
    private val words: DeskWords,
    private val clock: () -> Long,
    private val conversationId: String,
    private val onDispatched: (DeskTaskEntry) -> Unit = {},
) {
    /** Dedup and registration must be done together, otherwise the same sentence dispatched twice concurrently would be dispatched both times. */
    private val dispatching = Mutex()

    suspend fun execute(name: String, args: JsonObject): JsonObject = when (name) {
        DeskTools.DISPATCH -> dispatch(args)
        DeskTools.ADD -> withVerifiedTask(args) { id, words -> accepted(tasks.steer(id, words)) }
        DeskTools.ANSWER -> withVerifiedTask(args) { id, words -> accepted(tasks.answer(id, words)) }
        DeskTools.CANCEL -> cancel(args)
        else -> status("unsupported")
    }

    private suspend fun dispatch(args: JsonObject): JsonObject {
        val fragment = args.string("words").orEmpty()
        val words = verifiedWords(args) ?: return wordsRejected()
        val note = args.string("note").orEmpty()
        val title = args.string("title")?.ifBlank { null } ?: fragment.take(DESK_LINE_MAX_CHARS)
        // Dedup looks at which task the front desk means (the fragment picked, the note, the title): one sentence can dispatch several tasks, each carrying the same whole sentence
        val asked = listOf(fragment.trim(), note.trim(), title.trim()).joinToString("\n")
        return dispatching.withLock {
            val now = clock()
            // When the previous identical task has already ended (or the port no longer recognises it) it does not count as a duplicate, and is dispatched as a new task
            ledger.find(asked, since = now - DISPATCH_DEDUPE_MS)?.takeIf { isUnfinished(it.taskId) }?.let {
                return@withLock buildJsonObject { put("status", "already_dispatched"); put("task_id", it.taskId) }
            }
            val outcome = try {
                tasks.dispatch(words, note, conversationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "dispatch_error")
            }
            when (outcome) {
                is DispatchOutcome.Started -> {
                    record(DeskTaskEntry(outcome.taskId, title, words, now), asked)
                    buildJsonObject { put("status", "started"); put("task_id", outcome.taskId) }
                }
                is DispatchOutcome.Queued -> {
                    record(DeskTaskEntry(outcome.taskId, title, words, now), asked)
                    buildJsonObject { put("status", "queued"); put("task_id", outcome.taskId); put("position", outcome.position) }
                }
                is DispatchOutcome.Failed -> buildJsonObject { put("status", "failed"); put("reason", outcome.reason) }
            }
        }
    }

    /**
     * A message the user sent from the input box with files: it does not go through the front desk model and is dispatched directly as a new task (front desk tools do not take files). [typed] is the whole sentence the user typed,
     * and when not empty it still has to pass the check (with only files and no words, what is handed to the background is only the file lines the code wrote); for [prepare] see [DeskTaskPort.dispatchWithFiles].
     * The result has the same shape as dispatch_task. No dedup: the files differ each time. The dispatch lock is not held while the files are placed, so the front desk can still dispatch other tasks.
     */
    suspend fun dispatchWithFiles(typed: String, title: String, prepare: suspend (child: String) -> String?): JsonObject {
        val words = if (typed.isBlank()) typed else this.words.said(typed) ?: return wordsRejected()
        val outcome = try {
            tasks.dispatchWithFiles(conversationId, prepare)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "dispatch_error")
        }
        val name = title.trim().ifBlank { words }.take(DESK_LINE_MAX_CHARS)
        return when (outcome) {
            is DispatchOutcome.Started -> {
                record(DeskTaskEntry(outcome.taskId, name, words, clock()))
                buildJsonObject { put("status", "started"); put("task_id", outcome.taskId) }
            }
            is DispatchOutcome.Queued -> {
                record(DeskTaskEntry(outcome.taskId, name, words, clock()))
                buildJsonObject { put("status", "queued"); put("task_id", outcome.taskId); put("position", outcome.position) }
            }
            is DispatchOutcome.Failed -> buildJsonObject { put("status", "failed"); put("reason", outcome.reason) }
        }
    }

    private fun record(entry: DeskTaskEntry, asked: String = entry.words) {
        ledger.add(entry, asked)
        onDispatched(entry)
    }

    private fun isUnfinished(taskId: String): Boolean = tasks.state(taskId)?.value?.let { it !is TaskState.Terminal } ?: false

    private inline fun withVerifiedTask(args: JsonObject, action: (String, String) -> JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        val words = verifiedWords(args) ?: return wordsRejected()
        return action(id, words)
    }

    /** Stop one task: the id must have been dispatched, and the words must be from the user's current turn (words in a report or on the task board cannot make it stop). */
    private fun cancel(args: JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        args.string("words")?.takeIf { it.isNotBlank() }?.let(words::saidNow) ?: return wordsRejected()
        return accepted(tasks.cancel(id))
    }

    private fun knownTask(args: JsonObject): String? = args.string("task_id")?.takeIf { ledger.get(it) != null }

    /** The checked whole sentence: whichever sentence the user said that the front desk's fragment falls in, that sentence is handed over. */
    private fun verifiedWords(args: JsonObject): String? = args.string("words")?.takeIf { it.isNotBlank() }?.let(words::said)

    private fun accepted(ok: Boolean) = status(if (ok) "ok" else "not_accepted")

    private fun wordsRejected() = buildJsonObject { put("status", "rejected"); put("reason", "words_not_verified") }

    private fun status(value: String) = buildJsonObject { put("status", value) }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
}
