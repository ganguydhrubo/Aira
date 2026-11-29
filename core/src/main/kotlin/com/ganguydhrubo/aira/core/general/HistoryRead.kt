package com.ganguydhrubo.aira.core.general

import com.ganguydhrubo.aira.core.agent.NoticeTurn
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.screen.observation.Trust
import com.ganguydhrubo.aira.core.screen.observation.Untrusted
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunRecords
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.Args
import com.ganguydhrubo.aira.core.tool.Concurrency
import com.ganguydhrubo.aira.core.tool.Risk
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.ToolDef
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.tool.fail
import com.ganguydhrubo.aira.core.tool.int
import com.ganguydhrubo.aira.core.tool.okObj
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

const val HISTORY_READ = "history_read"

/**
 * Looks up the record of earlier turns of this conversation: without turn it lists the earlier turns (newest first: turn number, what the user said, the outcome, the time),
 * with turn it reads what was recorded for that turn (the full outcome, verification and confirmed progress, Aira's progress notes, the original text read), paged by item.
 * Only the turns brought in at the start of this run are known ([com.ganguydhrubo.aira.core.run.RunSpec.priorTurns], the same conversation), read only;
 * the original text comes from the run record (already masked and shortened when stored), with no screenshots. The original text read is handed to verification as an observation, so the answer may quote it.
 * Offered only when a run record was given and earlier turns that recorded a run exist.
 */
internal object HistoryRead : AgentTool {
    /** The most turns the list shows (newest first). */
    const val LIST_MAX = 20
    /** About how many characters all the items' original text on one page add up to (at least one item is given). */
    const val PAGE_CHARS = 8_000
    /** The most characters kept for one item of original text. */
    const val ITEM_CHARS = 2_000
    /** The most characters of the outcome kept when reading one turn. */
    const val OUTCOME_CHARS = 3_000
    /** How many characters of the user's own words and of the outcome are kept in the list. */
    private const val GIST_CHARS = 200

    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ENGLISH)

    override val verb = Verb.HistoryRead
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef(HISTORY_READ,
        Prompts.tool(HISTORY_READ, "page" to PAGE_CHARS),
        mapOf(
            "turn" to int("Which earlier turn to read: 1 = the turn just before this one, 2 = the one before that, and so on. Leave out to list the earlier turns.", 1),
            "offset" to int("Item to start from, from nextOffset of the previous call (default 0).", 0),
        ), emptyList())

    override fun available(ctx: ToolContext): Boolean =
        ctx.config.runRecords != null && ctx.config.runSpec?.priorTurns.orEmpty().any { it.runId != null }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val turns = ctx.config.runSpec!!.priorTurns.asReversed()
        val records = ctx.config.runRecords!!
        val n = a.int("turn", 1, Int.MAX_VALUE)
        val offset = a.int("offset", 0, Int.MAX_VALUE) ?: 0
        if (n == null) return list(turns, records)
        val turn = turns.getOrNull(n - 1)
            ?: return fail("turn_not_found", Feedback.format("history.turn_not_found", "count" to turns.size))
        return read(n, turn, records, offset)
    }

    private suspend fun list(turns: List<Turn>, records: RunRecords): ToolExecution {
        val shown = turns.take(LIST_MAX)
        val zone = ZoneId.systemDefault()
        val summaries = shown.map { t -> t.runId?.let { id -> safe(null) { records.summary(id) } } }
        return ToolExecution(okObj {
            put("turns", JsonArray(shown.mapIndexed { i, t ->
                val summary = summaries[i]
                buildJsonObject {
                    put("turn", i + 1)
                    put("said", clip(t.userText, GIST_CHARS))
                    put("status", t.status)
                    put("outcome", outcome(t, GIST_CHARS))
                    if (NoticeTurn.isNotice(t)) put(NOTICE, true)
                    summary?.let { put("time", time(it.startedAtMs, zone)) }
                    put("recorded", summary != null)
                }
            }))
            if (turns.size > shown.size) put("older", turns.size - shown.size)
        })
    }

    private suspend fun read(n: Int, t: Turn, records: RunRecords, offset: Int): ToolExecution {
        val id = t.runId
        val summary = id?.let { safe(null) { records.summary(it) } }
        val items = if (summary != null) items(safe(emptyList()) { records.events(id) }) else emptyList()
        val page = mutableListOf<Item>()
        var chars = 0
        for (item in items.drop(offset)) {
            if (page.isNotEmpty() && chars + item.text.length > PAGE_CHARS) break
            page += item
            chars += item.text.length
        }
        val next = offset + page.size
        val content = okObj {
            put("turn", n)
            put("said", t.userText)
            put("status", t.status)
            put("outcome", outcome(t, OUTCOME_CHARS))
            if (NoticeTurn.isNotice(t)) put(NOTICE, true)
            if (t.steers.isNotEmpty()) put("userAddedDuringTask", JsonArray(t.steers.map { JsonPrimitive(clip(it, GIST_CHARS)) }))
            summary?.let { put("time", time(it.startedAtMs, ZoneId.systemDefault())) }
            put("recorded", summary != null)
            if (summary == null) put("message", Feedback["history.not_recorded"])
            else {
                put("totalItems", items.size)
                put("items", JsonArray(page.mapIndexed { i, item ->
                    buildJsonObject {
                        put("n", offset + i)
                        put("kind", item.kind)
                        item.where?.let { put("where", it) }
                        put("text", if (item.untrusted) Untrusted.wrap(item.text) else item.text)
                    }
                }))
                if (next < items.size) put("nextOffset", next)
            }
        }
        // The original text read is handed to verification: when the answer uses something read in earlier turns, there is evidence to check (the source is recorded as history, not pointing back to the screen of that time)
        val observations = page.mapNotNull { item ->
            item.obsKind?.let { Observation(it, item.text, source = SOURCE, title = item.where, trust = if (item.untrusted) Trust.Untrusted else Trust.Trusted) }
        }
        return ToolExecution(content, observations = observations)
    }

    /** One readable item in the record: verification / progress, Aira's progress note (note), or the original text read (the kind of observation). */
    private class Item(val kind: String, val text: String, val where: String?, val untrusted: Boolean, val obsKind: ObsKind?)

    private fun items(events: List<RunEvent>): List<Item> {
        val seen = mutableSetOf<String>()
        return events.mapNotNull { e ->
            when (e) {
                // A reply without calls is that turn's answer, already in outcome
                is RunEvent.ModelReply -> e.text.trim().takeIf { e.acted && e.tool != null && it.isNotEmpty() && seen.add(it) }
                    ?.let { Item(NOTE, clip(it, ITEM_CHARS), null, false, null) }
                is RunEvent.Observed -> e.text.trim().takeIf { it.isNotEmpty() && seen.add(it) }?.let {
                    val o = e.observation()
                    Item(o.kind.wire, clip(it, ITEM_CHARS), o.title ?: o.place?.name, e.untrusted, o.kind)
                }
                is RunEvent.Criteria -> progress(e).takeIf { it.isNotEmpty() && seen.add(it) }
                    ?.let { Item(PROGRESS, clip(it, ITEM_CHARS), null, false, null) }
                else -> null
            }
        }
    }

    private fun progress(e: RunEvent.Criteria): String = buildString {
        if (e.criteria.isNotEmpty()) append("Acceptance: ").append(e.criteria.joinToString("; "))
        e.confirmedIds?.let { ids -> append("\nConfirmed goals: ").append(ids.size).append('/').append(e.criteria.size) }
        e.progress?.takeIf { e.confirmedIds == null }?.let { p ->
            if (isNotEmpty()) append('\n')
            append("Confirmed progress: ").append(p.name)
            if (p.done != null) append(' ').append(p.done)
            if (p.total != null) append('/').append(p.total)
            p.boundary?.takeIf(String::isNotBlank)?.let { append("; boundary: ").append(it) }
        }
        if (e.complete) {
            if (isNotEmpty()) append('\n')
            append("All acceptance criteria were reported met.")
        }
    }

    private fun time(ms: Long, zone: ZoneId) = TIME.format(Instant.ofEpochMilli(ms).atZone(zone))

    private fun clip(s: String, max: Int) = if (s.length <= max) s else s.take(max - 1) + "…"

    /**
     * The result of one turn. A notification-reminder turn ([NoticeTurn]) lists text written by other apps and other people: it is wrapped in untrusted markers and tagged [NOTICE] --
     * so the model knows this turn was not said by the user; when writing the run record its content is not recorded ([com.ganguydhrubo.aira.core.run.record.Redactor.result]).
     */
    private fun outcome(t: Turn, max: Int): String = clip(t.outcome, max).let { if (NoticeTurn.isNotice(t)) NoticeTurn.untrusted(it) else it }

    /** An error while reading the record counts as none: not finding it must not affect the task. */
    private suspend fun <T> safe(fallback: T, read: suspend () -> T): T =
        try { read() } catch (e: CancellationException) { throw e } catch (e: Exception) { fallback }

    /** The field in the result that marks "this turn was a notification reminder". */
    const val NOTICE = "notice"
    private const val NOTE = "note"
    private const val PROGRESS = "progress"
    private const val SOURCE = "history"
}
