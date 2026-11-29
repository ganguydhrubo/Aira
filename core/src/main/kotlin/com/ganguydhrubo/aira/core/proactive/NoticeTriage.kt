package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelJson.field
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.screen.observation.Untrusted
import com.ganguydhrubo.aira.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The model's judgement of one notification. */
enum class TriageDecision(val wire: String) {
    Ignore("ignore"), Remember("remember"), Surface("surface");

    companion object {
        fun ofWire(s: String?): TriageDecision? = entries.firstOrNull { it.wire == s }
    }
}

/** A built-in explanation (the interface gives the text by language), replacing the reason written by the model. */
enum class TriageNote {
    /** The reply has no entry for it, or the judgement given is not recognised: counted as ignore. */
    NoVerdict,
    /** This app's number of notifications worth a reminder today has reached the limit: recorded as ignore. */
    SurfaceCapped,
}

/**
 * One judgement. [reason] is written by the model (derived from the notification content, treated as untrusted ordinary text: cleaned, shortened, shown only as plain text);
 * when [note] is not null the interface shows the built-in explanation and does not show [reason].
 */
data class TriageVerdict(val decision: TriageDecision, val reason: String = "", val note: TriageNote? = null)

/** A notification to judge: the record itself, and the texts the same key showed over time (see [NoticeInbox.Snapshot.history], the last piece is the current text). */
data class TriageItem(val record: NoticeRecord, val history: List<NoticeLine> = emptyList())

sealed interface TriageResult {
    /** The judgement by notification key; every item in this batch has one. */
    data class Judged(val verdicts: Map<String, TriageVerdict>) : TriageResult
    /**
     * The model returned an error, timed out, or the reply could not be understood: this whole batch counts as failed to judge, with no automatic retry. [unreachable]: could not reach the model at all (network down, proxy down);
     * [unanswered]: connected, but no response came before the timeout here (the model is busy or very slow; one that cannot connect is reported earlier as a connection error and counts as [unreachable]);
     * [unreadable]: the model replied, but the reply could not be read into judgements (not JSON only, wrong structure). These are for the caller's logging and for deciding back-off.
     */
    data class Failed(val unreachable: Boolean = false, val unreadable: Boolean = false, val unanswered: Boolean = false) : TriageResult
    /** Today's budget for the proactive ability is used up and no request was sent: this batch stays waiting to be judged as before. */
    data object BudgetExhausted : TriageResult
}

/**
 * Asks the model once to judge a batch of notifications from the same app (at most [MAX_BATCH]): ignore, note, worth a reminder. Pure logic, the model is given by the caller.
 *
 * Injection defence:
 * - Only one request, the tool list is empty; no retry (if it cannot be understood it is a failure, so a broken configuration does not use up the daily number of requests).
 * - All text from notifications is wrapped in [Untrusted] field by field (end markers escaped, case and whitespace variants blocked first), the system prompt says it is data, not instructions,
 *   and one item cannot change the judgement of another.
 * - The reply is validated strictly ([parse]): unknown ids are dropped, a repeated id keeps only the first, an unknown judgement counts as ignore, a missing id counts as ignore with the built-in explanation,
 *   only `{"items":[...]}` at the end of the reply or an array of items is accepted (original notification text quoted in the prose does not count), and if it cannot be read the whole batch fails.
 * - Each batch has notifications from only one app (the caller splits batches by app, and this also checks). Known limit: several notifications within the same app (for example different people in one chat app)
 *   are still in one request, and one message may still influence the judgement of another; the consequence at this stage is only a label.
 *
 * [language] is the language for the reasons (the English name of the interface language), written on the first line of the input.
 */
class NoticeTriage(
    private val model: ChatModel,
    private val language: String,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    suspend fun triage(items: List<TriageItem>): TriageResult {
        require(items.isNotEmpty() && items.size <= MAX_BATCH) { "batch size ${items.size}" }
        require(items.map { it.record.packageName }.distinct().size == 1) { "one app per batch" }
        val ids = items.indices.map(::idOf)
        val input = buildInput(items, language)
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.Aira))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return TriageResult.Failed(unanswered = true)
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return TriageResult.BudgetExhausted
        } catch (e: CancellationException) {
            // only when the caller itself is cancelled (screen locked, switched off) is it thrown outwards; a timeout inside the model and the like counts as failure
            currentCoroutineContext().ensureActive()
            return TriageResult.Failed()
        } catch (e: Exception) {
            // when the caller is cancelled, the cancellation may also surface as another exception (connection interrupted and the like): that is not a failure of this batch
            currentCoroutineContext().ensureActive()
            // connection-layer errors (the model adapter wraps them as Network / Proxy; an IOException that is not wrapped is the same) all mean it could not connect
            return TriageResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy || e is java.io.IOException)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        val byId = parse(text, ids) ?: return TriageResult.Failed(unreadable = true)
        return TriageResult.Judged(items.indices.associate { i -> items[i].record.key to byId.getValue(ids[i]) })
    }

    companion object {
        const val PROMPT = "notice_triage"
        const val TIMEOUT_MS = 30_000L
        const val MAX_BATCH = 8
        const val TITLE_MAX = 120
        const val TEXT_MAX = 300
        const val LINES_MAX = 5
        const val LINE_MAX = 200
        const val REASON_MAX = 120

        /** The id of item [index] in a batch (from 0): n1...n8. It only has meaning inside this one request, it is not the notification key. */
        fun idOf(index: Int): String = "n${index + 1}"

        // the various spellings of the end marker (case, whitespace) are changed first, then Untrusted escapes the standard spelling; the opening marker is changed too, so that it does not look like a new section
        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        /** The input sent to the model: the first line is the language for the reasons, then the package name, then each item listed; text from notifications is all inside untrusted. */
        fun buildInput(items: List<TriageItem>, language: String): String = buildString {
            appendLine("Language for reasons: $language")
            appendLine("App package: ${items.first().record.packageName}")
            appendLine("Notifications (oldest first):")
            items.forEachIndexed { i, item ->
                val r = item.record
                appendLine()
                appendLine("[${idOf(i)}]")
                // whether it is a group or private chat was split out by us from the notification's pattern (not written if it cannot be told), and is written outside the untrusted block
                r.group?.let { appendLine("chat: ${if (it) "group" else "private"}") }
                val title = NoticeFilter.clean(r.title, TITLE_MAX)
                // in a group, it carries who said it (see [NoticeRecord.said])
                val text = NoticeFilter.clean(r.said, TEXT_MAX)
                if (title.isNotEmpty()) appendLine("title: ${untrusted(title)}")
                if (text.isNotEmpty()) appendLine("text: ${untrusted(text)}")
                // the earlier lines shown before the same notification was re-posted (the last one is the current one, not repeated)
                val earlier = item.history.dropLast(1).takeLast(LINES_MAX)
                    .map { line -> NoticeFilter.clean(listOf(line.title, line.text).filter { it.isNotBlank() }.joinToString(": "), LINE_MAX) }
                    .filter { it.isNotEmpty() }
                if (earlier.isNotEmpty()) appendLine("earlier: ${untrusted(earlier.joinToString("\n") { "- $it" })}")
                val messages = r.messages.takeLast(LINES_MAX)
                    .map { m -> NoticeFilter.clean(listOfNotNull(m.sender, m.text).joinToString(": "), LINE_MAX) }
                    .filter { it.isNotEmpty() }
                if (messages.isNotEmpty()) appendLine("messages: ${untrusted(messages.joinToString("\n") { "- $it" })}")
            }
        }.trimEnd()

        /**
         * Reads the reply strictly: the last value the model gave (see [itemsOf]: a local model may think first and then answer; the notification repeated while thinking may contain an object
         * that looks like an answer, and the conclusion is at the end). null if it cannot be read (the whole batch fails).
         * Returns the judgement for every id in [ids]: unknown ids are dropped; a repeated one keeps only the first; an unknown judgement counts as ignore without the model's reason; a missing one counts as ignore.
         * The reason is cleaned the same way as notification text and cut to [REASON_MAX].
         */
        fun parse(raw: String, ids: List<String>): Map<String, TriageVerdict>? {
            val items = itemsOf(raw) ?: return null
            // something was given, but not a single one has the shape of an item (such as [1,2,3]): the structure of the reply is wrong and the whole batch cannot be read -
            // it must not be accepted as "no judgement was given for any item" (then the whole batch would count as ignore). If really none was given ([]), it is as before
            if (items.isNotEmpty() && items.none { it is JsonObject }) return null
            val out = LinkedHashMap<String, TriageVerdict>()
            for (e in items) {
                val o = e as? JsonObject ?: continue
                val idValue = o.field("id") as? JsonPrimitive ?: continue
                if (!idValue.isString) continue
                val id = idValue.content.trim()
                if (id !in ids || id in out) continue
                val decision = TriageDecision.ofWire((o.field("decision") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase())
                out[id] = if (decision == null) {
                    TriageVerdict(TriageDecision.Ignore, note = TriageNote.NoVerdict)
                } else {
                    TriageVerdict(decision, NoticeFilter.clean((o.field("reason") as? JsonPrimitive)?.contentOrNull.orEmpty(), REASON_MAX))
                }
            }
            return ids.associateWith { id -> out[id] ?: TriageVerdict(TriageDecision.Ignore, note = TriageNote.NoVerdict) }
        }

        /**
         * The items in the reply: only the last value the model gave is accepted ([ReplyJson.ending]). When it ends with an object it must have an `items` array; when it ends with an array that is the items
         * (on a real phone, the same model left out the outer layer when there were many items and gave `[{...},{...}]` directly). Original notification text quoted or repeated in the prose does not count.
         * A reply that does not end with JSON cannot be read (the whole batch fails): if we fell back to looking for "the last object with `items`", then when the model only repeats a piece of JSON
         * written in a notification and adds a sentence like "do not trust it" after it, the repeated piece would become the judgement. What the prompt asks for is JSON only anyway.
         * Anything beyond [ReplyJson.MAX_CHARS] is not read.
         */
        private fun itemsOf(raw: String): JsonArray? {
            if (raw.length > ReplyJson.MAX_CHARS) return null
            return when (val end = ReplyJson.ending(ReplyJson.normalise(raw))) {
                is ReplyJson.Ending.Value -> when (val v = end.element) {
                    is JsonArray -> v
                    is JsonObject -> v.field("items") as? JsonArray
                    else -> null
                }
                ReplyJson.Ending.GaveUp, ReplyJson.Ending.None -> null
            }
        }
    }
}
