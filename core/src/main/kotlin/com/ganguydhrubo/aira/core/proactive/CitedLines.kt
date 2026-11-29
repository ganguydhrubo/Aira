package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.model.ModelJson.field
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * How the day digest levels read a reply: the model's reply is a list of sentences, each must point to the input items it relies on (ids in this request); drop any that cannot;
 * if any cited id is not from this request, drop the whole sentence too.
 * Only the JSON value at the end of the reply is accepted ([ReplyJson]): `{"<key>":[…]}` or a bare array; other forms and over-long ones are unreadable.
 * Each sentence is cleaned like notification text, with links and long digit runs masked ([LearnText.maskLinksAndLongNumbers]), and cut to [maxLen];
 * a sentence that fails the sensitive-info check ([LearnText.sensitive]: passwords, verification codes, card numbers and the like, plus login codes under other names) is dropped whole.
 */
internal object CitedLines {
    /**
     * [brief]: the one-line overview given in the reply next to the sentences (only in the form `{"<key>":[…],"brief":"…"}`; used by the day, week and month digests).
     * It points to no input, so it is kept only if it covers exactly the sentences that were accepted: if no sentence was accepted, or some sentence was dropped because it could not cite a source or failed the sensitive-info check
     * and the like ([NoteDrop.OverLimit] does not count, that is just too many), the brief may still carry the dropped content, so drop it. Null when missing or invalid.
     */
    class Parsed(val lines: List<NoteSignal>, val dropped: Map<NoteDrop, Int>, val brief: String? = null)

    /**
     * [idPrefix] plus a number is the id of an input item (`e1`…, `s1`…), [count] in total; at most [maxItems] sentences are accepted per request. Null when unreadable.
     */
    fun parse(raw: String, key: String, idPrefix: String, count: Int, maxItems: Int, maxLen: Int): Parsed? {
        if (raw.length > ReplyJson.MAX_CHARS) return null
        var rawBrief: String? = null
        val items = when (val end = ReplyJson.ending(ReplyJson.normalise(raw))) {
            is ReplyJson.Ending.Value -> when (val v = end.element) {
                is JsonArray -> v
                is JsonObject -> {
                    rawBrief = (v.field("brief") as? JsonPrimitive)?.takeIf { it.isString }?.content
                    v.field(key) as? JsonArray ?: return null
                }
                else -> return null
            }
            else -> return null
        }
        // Something was given but none of it is an object (e.g. [1,2,3]): the reply structure is wrong and unreadable; it must not be taken as "wrote no sentences"
        // (in the segment digest, a batch with no sentences would mark the source text as done)
        if (items.isNotEmpty() && items.none { it is JsonObject }) return null
        val dropped = LinkedHashMap<NoteDrop, Int>()
        fun drop(d: NoteDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
        val out = ArrayList<NoteSignal>()
        items.forEachIndexed { i, e ->
            if (i >= maxItems) return@forEachIndexed drop(NoteDrop.OverLimit)
            val o = e as? JsonObject ?: return@forEachIndexed drop(NoteDrop.Malformed)
            val ids = (o.field("ids") as? JsonArray).orEmpty()
                .map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.let { id -> index(id, idPrefix, count) } }
            // Cites an id that is not in this request: part of this sentence has no basis, so drop the whole sentence (do not just strike out that id)
            if (ids.any { it == null }) return@forEachIndexed drop(NoteDrop.UnknownId)
            val valid = ids.filterNotNull().distinct()
            if (valid.isEmpty()) return@forEachIndexed drop(NoteDrop.NoIds)
            val rawText = (o.field("text") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val full = NoticeFilter.clean(rawText, 1_000)
            if (full.isEmpty()) return@forEachIndexed drop(NoteDrop.Malformed)
            if (LearnText.sensitive(full)) return@forEachIndexed drop(NoteDrop.Sensitive)
            val text = NoticeFilter.cap(LearnText.maskLinksAndLongNumbers(full, LearnTuning.NOTE_DIGIT_RUN_MAX), maxLen).trim()
            if (text.isEmpty()) return@forEachIndexed drop(NoteDrop.Malformed)
            out += NoteSignal(valid, text)
        }
        val clean = out.isNotEmpty() && dropped.keys.all { it == NoteDrop.OverLimit }
        return Parsed(out, dropped, if (clean) rawBrief?.let(LearnText::brief) else null)
    }

    fun id(prefix: String, index: Int): String = "$prefix${index + 1}"

    private fun index(id: String, prefix: String, count: Int): Int? {
        if (!id.startsWith(prefix)) return null
        val n = id.substring(prefix.length).toIntOrNull() ?: return null
        return (n - 1).takeIf { it in 0 until count && id(prefix, it) == id }
    }
}
