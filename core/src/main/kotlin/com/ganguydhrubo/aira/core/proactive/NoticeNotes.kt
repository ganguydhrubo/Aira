package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.screen.observation.Untrusted
import com.ganguydhrubo.aira.core.prompt.Prompts
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** A validated segment summary line: [entries] are the pieces of notifications it is based on (indexes in this batch, at least one), [text] is the cleaned and masked sentence. */
data class NoteSignal(val entries: List<Int>, val text: String)

/** Why a line was dropped (only counted, no content). */
enum class NoteDrop {
    /** Those beyond [LearnTuning.NOTES_MAX]. */
    OverLimit,
    /** Not an object, or has no text. */
    Malformed,
    /** The notification id it cites is not in this batch (counted once for each such id in a line). */
    UnknownId,
    /** Not a single valid notification id: a line that cannot name its basis is not wanted. */
    NoIds,
    /** Cannot pass the sensitive-information gate (passwords, verification codes, card numbers and the like). */
    Sensitive,
}

sealed interface NotesResult {
    data class Noted(val notes: List<NoteSignal>, val dropped: Map<NoteDrop, Int>) : NotesResult
    /** [unreachable]: could not reach the model at all, so this batch is kept; otherwise this batch counts as done (not sent again). Same meaning as [LearnResult.Failed]. */
    data class Failed(val unreachable: Boolean = false) : NotesResult
    data object BudgetExhausted : NotesResult
}

/**
 * Level 1 of the daily message summary: a batch of original notifications from the same app (at most [LearnTuning.NOTES_BATCH_MAX] pieces) -> a few lines of "what happened".
 * Each line must point to the pieces of notifications it is based on (ids in this batch), and one that cannot point to any is not wanted: the levels above (day, week) only work on these lines,
 * and having a basis is what allows checking back. Only new lines are added, earlier ones are not rewritten (rewriting the same summary many times carries errors further and further). Pure logic, the model is given by the caller.
 *
 * Injection defence is the same as [NoticeLearn]: only one request, the tool list is empty, with a timeout; all notification text is inside [Untrusted]; one batch has only one app;
 * the reply is only read from the JSON value at the end ([ReplyJson]), validated strictly. URLs and long digit strings (tracking numbers, card numbers, phone numbers) in a line are masked,
 * and a whole line that cannot pass [SensitiveFilter] is not wanted.
 */
class NoticeNotes(private val model: ChatModel, private val language: String, private val timeoutMs: Long = LearnTuning.TIMEOUT_MS) {
    suspend fun note(packageName: String, entries: List<NoticeEntry>, zone: ZoneId): NotesResult {
        require(entries.isNotEmpty() && entries.size <= LearnTuning.NOTES_BATCH_MAX) { "batch size ${entries.size}" }
        require(entries.all { it.packageName == packageName }) { "one app per batch" }
        val messages = listOf(Message(Role.User, listOf(Part.Text(buildInput(packageName, entries, language, zone))), Author.Aira))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return NotesResult.Failed()
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return NotesResult.BudgetExhausted
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            return NotesResult.Failed()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return NotesResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        return parse(text, entries.size) ?: NotesResult.Failed()
    }

    companion object {
        const val PROMPT = "notice_notes"

        fun entryId(index: Int): String = CitedLines.id("e", index)

        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)
        private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        /** The input sent to the model: language, package name, then each piece listed (the time and group-or-private are ours, outside the untrusted block). */
        fun buildInput(packageName: String, entries: List<NoticeEntry>, language: String, zone: ZoneId): String = buildString {
            appendLine("Language for notes: $language")
            appendLine("App package: $packageName")
            appendLine()
            appendLine("Notifications (oldest first):")
            entries.forEachIndexed { i, e ->
                appendLine()
                appendLine("[${entryId(i)}] time: ${TIME.format(Instant.ofEpochMilli(e.atMs).atZone(zone))}")
                e.group?.let { appendLine("chat: ${if (it) "group" else "private"}") }
                val title = NoticeFilter.clean(e.title, LearnTuning.TITLE_MAX)
                val said = NoticeFilter.clean(listOfNotNull(e.sender?.takeIf(String::isNotBlank), e.text).joinToString(": "), LearnTuning.TEXT_MAX)
                if (title.isNotEmpty()) appendLine("title: ${untrusted(title)}")
                if (said.isNotEmpty()) appendLine("text: ${untrusted(said)}")
            }
        }.trimEnd()

        /**
         * Reads the reply strictly: the JSON value at the end must be `{"notes":[...]}` or directly an array; other shapes and overlong ones cannot be read (null, the whole batch counts as failed).
         * Each line: must have at least one notification id from this batch and must have text; the text is cleaned, URLs and long digit strings are masked, and it is cut to [LearnTuning.NOTE_MAX].
         */
        fun parse(raw: String, entryCount: Int): NotesResult.Noted? =
            CitedLines.parse(raw, "notes", "e", entryCount, LearnTuning.NOTES_MAX, LearnTuning.NOTE_MAX)?.let { NotesResult.Noted(it.lines, it.dropped) }
    }
}
