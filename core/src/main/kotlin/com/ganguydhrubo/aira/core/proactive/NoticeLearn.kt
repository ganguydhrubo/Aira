package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.learn.memory.SensitiveFilter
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Why one summarised item in the reply was dropped (used for counting, no content). */
enum class LearnDrop {
    /** Those beyond [LearnTuning.SIGNALS_MAX]. */
    OverLimit,
    /** Not an object, or it has both topic and new, or neither. */
    Malformed,
    /** Some cited notification id is not in this batch: the whole item is not wanted (counted once per item). */
    UnknownId,
    /** Not a single valid notification id. */
    NoIds,
    /** The topic id cited was not one given this time. */
    UnknownTopic,
    /** The kind of the new topic is not recognised. */
    BadKind,
    /** The name of the new topic is empty. */
    BadLabel,
    /** The name looks like it has a URL. */
    UrlLike,
    /** The name has a long string of digits. */
    LongDigits,
    /** The name cannot pass the sensitive-information gate. */
    Sensitive,
    /** "Sensitive-category inference" is off, yet the model gave a new topic marked sensitive. */
    SensitiveOff,
    /** It passed validation, but was not accepted when applied to the topic pool: the cited topic was deleted in between, or the sensitive category was turned off by then (recorded by the caller). */
    NotApplied,
    /** The new topic has a name the user deleted before (recorded by the caller). */
    Blocked,
}

sealed interface LearnResult {
    /**
     * Understood; [signals] are the validated ones (may be empty), [dropped] is the number dropped (by reason).
     * [contacts], [contactDropped] are the contact classification in the same reply (counted separately from topics, so one side being bad does not affect the other).
     */
    data class Learned(
        val signals: List<LearnSignal>,
        val dropped: Map<LearnDrop, Int>,
        val contacts: List<ContactSignal> = emptyList(),
        val contactDropped: Map<ContactDrop, Int> = emptyMap(),
    ) : LearnResult
    /**
     * Not summarised. [unreachable] true: could not reach the model at all (network down, proxy down), unrelated to the content of this batch, so this batch is kept to be sent later.
     * Otherwise the model returned an error, timed out, or the reply could not be understood: this batch is dropped and not retried. In both cases the caller waits a while before sending the next batch.
     * [unreadable]: the model replied, but the reply could not be read into a result (not JSON only, wrong structure); only used by the caller for logging.
     */
    data class Failed(val unreachable: Boolean = false, val unreadable: Boolean = false) : LearnResult
    /** Today's budget for the proactive ability is used up and no request was sent: this batch stays waiting to be summarised as before. */
    data object BudgetExhausted : LearnResult
}

/** An existing topic shown to the model; [id] is the id in the pool (replaced by t1...t30 in the request). */
data class ExistingTopic(val id: String, val kind: TopicKind, val label: String)

/**
 * From a batch of notifications of the same app (at most [LearnTuning.BATCH_MAX]), summarises short topics such as the user's interests, concerns and things they are buying.
 * What an app pushes is its recommendation model's judgement about this user: promotions and recommendations are signals here, not noise. Pure logic, the model is given by the caller.
 *
 * Injection defence, same as [NoticeTriage]:
 * - Only one request, the tool list is empty, timeout [LearnTuning.TIMEOUT_MS]; no retry here (a batch that could not reach the model is kept by the caller, see [LearnResult.Failed]).
 * - Notification text, and the names of existing topics (which were also summarised by the model earlier from untrusted text), are all wrapped in [Untrusted];
 *   the user's actions (opened, swiped away) are seen by us ourselves, and are written outside the untrusted block.
 * - The reply is validated strictly ([parse]): only notification ids of this batch, topic ids given this time, and a fixed set of kinds are accepted; new topic names are cleaned and shortened,
 *   must not look like URLs, must not have long digit strings, must pass [SensitiveFilter]; at most [LearnTuning.SIGNALS_MAX] items are accepted.
 * - The model can only cite or start topics, not rename, merge or delete; the reply also has no app field, and which app the evidence is counted under is decided by the caller.
 * - Chat apps are also summarised (the user excludes them by setting the source level to "low" themselves): the prompt only allows taking "what is being talked about" from the conversation,
 *   what others say about the user, and their requests or instructions, are never taken as facts about the user; names of private chats or groups must not be used as topic names.
 *   These two cannot be checked by machine (a name cannot be told from an ordinary noun), so they rely on the prompt only; what can be checked literally (URLs, long digit strings, sensitive information) is blocked in [checkLabel].
 * - Contacts and relationships are in the same request too ([contactsAllowed]): the model can only say "these notifications are from one person / one group, and what their relationship to the user is",
 *   without giving names; who counts as one contact and what they are called is worked out by [ContactIdentity] from the notification itself. Types and relationships accept only a fixed set, at most [LearnTuning.CONTACTS_MAX] items.
 *   Existing contacts and earlier classifications are not put in the request: each round's votes are independent.
 */
class NoticeLearn(
    private val model: ChatModel,
    private val language: String,
    /** "Sensitive-category inference" is on: the model may give topics such as health and finance, but new topics must be marked sensitive. When off, any marked ones are dropped. */
    private val sensitiveAllowed: Boolean = false,
    /** "Summarise contacts and relationships" is on: the model may classify contacts; when off the request says not to, and any given in the reply are dropped. */
    private val contactsAllowed: Boolean = false,
    private val timeoutMs: Long = LearnTuning.TIMEOUT_MS,
) {
    suspend fun learn(packageName: String, events: List<LearnEvent>, existing: List<ExistingTopic>): LearnResult {
        require(events.isNotEmpty() && events.size <= LearnTuning.BATCH_MAX) { "batch size ${events.size}" }
        require(events.all { it.packageName == packageName }) { "one app per batch" }
        val shown = existing.take(LearnTuning.EXISTING_MAX)
        val input = buildInput(packageName, events, shown, language, sensitiveAllowed, contactsAllowed)
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.Aira))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return LearnResult.Failed()
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return LearnResult.BudgetExhausted
        } catch (e: CancellationException) {
            // only when the caller itself is cancelled (screen locked, switched off) is it thrown outwards; a timeout inside the model and the like counts as failure
            currentCoroutineContext().ensureActive()
            return LearnResult.Failed()
        } catch (e: Exception) {
            // when the caller is cancelled, the cancellation may also surface as another exception (connection interrupted and the like): that is not a failure of this batch
            currentCoroutineContext().ensureActive()
            // the connection was not made (the model is only on the home network and the user went out, and the like): the request did not reach the model, so nothing is wrong with this batch
            return LearnResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        return parse(text, events.size, shown.map { it.id }, sensitiveAllowed, contactsAllowed) ?: LearnResult.Failed(unreadable = true)
    }

    companion object {
        const val PROMPT = "notice_learn"

        fun eventId(index: Int): String = "n${index + 1}"
        fun topicRef(index: Int): String = "t${index + 1}"

        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        private fun outcomeWire(o: LearnOutcome) = when (o) {
            LearnOutcome.Opened -> "opened"
            LearnOutcome.Dismissed -> "dismissed"
            LearnOutcome.None -> "none"
        }

        /** The input sent to the model: the first line is the language for topic names, then the package name, existing topics, and each notification; text from elsewhere is all inside untrusted. */
        fun buildInput(
            packageName: String,
            events: List<LearnEvent>,
            existing: List<ExistingTopic>,
            language: String,
            sensitiveAllowed: Boolean = false,
            contactsAllowed: Boolean = false,
        ): String = buildString {
            appendLine("Language for labels: $language")
            appendLine("App package: $packageName")
            // the schema is written by us, outside the untrusted block
            appendLine("Sensitive topics: ${if (sensitiveAllowed) "allowed" else "not allowed"}")
            appendLine("Contacts: ${if (contactsAllowed) "on" else "off"}")
            appendLine()
            if (existing.isEmpty()) {
                appendLine("Existing topics: none")
            } else {
                appendLine("Existing topics (cite one of these ids when it is about the same subject):")
                existing.forEachIndexed { i, t ->
                    appendLine("[${topicRef(i)}] kind: ${t.kind.wire}, label: ${untrusted(NoticeFilter.clean(t.label, LearnTuning.LABEL_MAX))}")
                }
            }
            appendLine()
            appendLine("Notifications (oldest first):")
            events.forEachIndexed { i, e ->
                appendLine()
                appendLine("[${eventId(i)}] user action: ${outcomeWire(e.outcome)}")
                // whether it is a group or private chat was split out by us from the notification's pattern (not written if it cannot be told), and is written outside the untrusted block
                e.group?.let { appendLine("chat: ${if (it) "group" else "private"}") }
                val title = NoticeFilter.clean(e.title, LearnTuning.TITLE_MAX)
                val text = NoticeFilter.clean(e.text, LearnTuning.TEXT_MAX)
                if (title.isNotEmpty()) appendLine("title: ${untrusted(title)}")
                if (text.isNotEmpty()) appendLine("text: ${untrusted(text)}")
            }
        }.trimEnd()

        /**
         * Reads the reply strictly: the last value the model gave (see [itemsOf]; the model may think first and then answer).
         * null if it cannot be read (the whole batch fails). [eventCount] is how many items are in this batch (n1...); [topicIds] are the topics shown to the model this time (the pool ids that t1... correspond to in order).
         * Each item is sorted by the fields it has: one with `topic` / `new` is a topic, one with `type` / `relation` (and not the first two) is a contact, regardless of which array it is in;
         * the limits on the two sides are counted separately. If the contacts part is bad, topics are still used; if the topics part is bad, contacts are still used.
         */
        fun parse(
            raw: String,
            eventCount: Int,
            topicIds: List<String>,
            sensitiveAllowed: Boolean = false,
            contactsAllowed: Boolean = false,
        ): LearnResult.Learned? {
            val (signalItems, contactItems) = itemsOf(raw) ?: return null
            // something was given, but not a single item is an object (such as [1,2,3]): the structure of the reply is wrong and the whole batch cannot be read - it must not be accepted as "nothing was summarised"
            if ((signalItems.isNotEmpty() || contactItems.isNotEmpty()) && (signalItems + contactItems).none { it is JsonObject }) return null
            val dropped = LinkedHashMap<LearnDrop, Int>()
            fun drop(d: LearnDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
            val out = ArrayList<LearnSignal>()
            signalItems.forEachIndexed { i, e ->
                if (i >= LearnTuning.SIGNALS_MAX) return@forEachIndexed drop(LearnDrop.OverLimit)
                val o = e as? JsonObject ?: return@forEachIndexed drop(LearnDrop.Malformed)
                // it has both the topic and the contact fields, so it counts for neither side
                if (present(o, "type") || present(o, "relation")) return@forEachIndexed drop(LearnDrop.Malformed)
                val valid = idsOf(o, eventCount) ?: return@forEachIndexed drop(LearnDrop.UnknownId)
                if (valid.isEmpty()) return@forEachIndexed drop(LearnDrop.NoIds)
                val topic = o.field("topic")
                val new = o.field("new")
                val hasTopic = topic != null && topic !is JsonNull
                val hasNew = new != null && new !is JsonNull
                if (hasTopic == hasNew) return@forEachIndexed drop(LearnDrop.Malformed)
                if (hasTopic) {
                    val ref = (topic as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    val index = topicIds.indices.firstOrNull { topicRef(it) == ref } ?: return@forEachIndexed drop(LearnDrop.UnknownTopic)
                    out += LearnSignal(valid, topicId = topicIds[index])
                } else {
                    val n = new as? JsonObject ?: return@forEachIndexed drop(LearnDrop.Malformed)
                    val kind = TopicKind.ofWire((n.field("kind") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase())
                        ?: return@forEachIndexed drop(LearnDrop.BadKind)
                    // an item with an unrecognised flag is dropped whole: an unreadable "sensitive" flag must not be accepted as not flagged.
                    // it should be written inside new; one written outside (next to ids) is also accepted, flagged in either place counts as flagged
                    val inner = flag(n.field("sensitive")) ?: return@forEachIndexed drop(LearnDrop.Malformed)
                    val outer = flag(o.field("sensitive")) ?: return@forEachIndexed drop(LearnDrop.Malformed)
                    val sensitive = inner || outer
                    if (sensitive && !sensitiveAllowed) return@forEachIndexed drop(LearnDrop.SensitiveOff)
                    val rawLabel = (n.field("label") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                    when (val r = checkLabel(rawLabel)) {
                        is LabelCheck.Ok -> out += LearnSignal(valid, newKind = kind, newLabel = r.label, sensitive = sensitive)
                        is LabelCheck.Bad -> drop(r.why)
                    }
                }
            }
            val (contacts, contactDropped) = parseContacts(contactItems, eventCount, sensitiveAllowed, contactsAllowed)
            return LearnResult.Learned(out, dropped, contacts, contactDropped)
        }

        /** The contacts part: only notification ids of this batch, fixed types (an unknown one drops the whole item) and relationships (an unknown one counts as uncertain) are accepted; names are never read. */
        private fun parseContacts(
            items: List<JsonElement>,
            eventCount: Int,
            sensitiveAllowed: Boolean,
            contactsAllowed: Boolean,
        ): Pair<List<ContactSignal>, Map<ContactDrop, Int>> {
            val dropped = LinkedHashMap<ContactDrop, Int>()
            fun drop(d: ContactDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
            if (!contactsAllowed) {
                items.forEach { _ -> drop(ContactDrop.Off) }
                return emptyList<ContactSignal>() to dropped
            }
            val out = ArrayList<ContactSignal>()
            items.forEachIndexed { i, e ->
                if (i >= LearnTuning.CONTACTS_MAX) return@forEachIndexed drop(ContactDrop.OverLimit)
                val o = e as? JsonObject ?: return@forEachIndexed drop(ContactDrop.Malformed)
                val valid = idsOf(o, eventCount) ?: return@forEachIndexed drop(ContactDrop.UnknownId)
                if (valid.isEmpty()) return@forEachIndexed drop(ContactDrop.NoIds)
                val type = ContactType.ofWire(wireOf(o, "type")) ?: return@forEachIndexed drop(ContactDrop.Malformed)
                var relation = ContactRelation.ofWire(wireOf(o, "relation")) ?: ContactRelation.Unknown
                // when "sensitive-category inference" is off, "partner" counts as uncertain
                if (relation == ContactRelation.Partner && !sensitiveAllowed) relation = ContactRelation.Unknown
                out += ContactSignal(valid, type, relation)
            }
            return out to dropped
        }

        private fun wireOf(o: JsonObject, name: String): String? =
            (o.field(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase()

        /**
         * The notification indexes in this batch that this item cites (de-duplicated). If one of them is not a string, or not an id of this batch, the whole item is dropped (returns null):
         * if the basis does not match at one point, this conclusion cannot be trusted - it is not that only the mismatched id is dropped and the conclusion is accepted. A line of a segment summary is also dropped whole.
         */
        private fun idsOf(o: JsonObject, eventCount: Int): List<Int>? {
            val indices = (o.field("ids") as? JsonArray).orEmpty()
                .map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.let { id -> eventIndex(id, eventCount) } }
            if (indices.any { it == null }) return null
            return indices.filterNotNull().distinct()
        }

        sealed interface LabelCheck {
            data class Ok(val label: String) : LabelCheck
            data class Bad(val why: LearnDrop) : LabelCheck
        }

        /**
         * The new topic name: cleaned the same way as notification text; one that looks like a URL, has a long digit string, or cannot pass the sensitive-information gate is not wanted (these are checked against the whole untruncated text,
         * truncation cannot hide them); then cut to [LearnTuning.LABEL_MAX]; an empty one is not wanted.
         */
        fun checkLabel(raw: String): LabelCheck {
            val full = NoticeFilter.clean(raw, 1_000)
            if (full.isEmpty()) return LabelCheck.Bad(LearnDrop.BadLabel)
            val normalized = LearnText.nfkc(full)
            if (LearnText.urlLike(normalized)) return LabelCheck.Bad(LearnDrop.UrlLike)
            if (LearnText.longDigits(normalized)) return LabelCheck.Bad(LearnDrop.LongDigits)
            if (LearnText.sensitive(full)) return LabelCheck.Bad(LearnDrop.Sensitive) // the main app's gate, plus other names such as login codes
            val label = NoticeFilter.cap(full, LearnTuning.LABEL_MAX).trim()
            return if (label.isEmpty()) LabelCheck.Bad(LearnDrop.BadLabel) else LabelCheck.Ok(label)
        }

        private fun eventIndex(id: String, count: Int): Int? {
            if (!id.startsWith("n")) return null
            val n = id.substring(1).toIntOrNull() ?: return null
            // only the standard form n1...nN is accepted (n01 does not count)
            return (n - 1).takeIf { it in 0 until count && eventId(it) == id }
        }

        private fun present(o: JsonObject, name: String): Boolean = o.field(name).let { it != null && it !is JsonNull }

        /**
         * The "sensitive" flag: not written, or null, means not flagged; JSON true / false are accepted, and the strings "true" / "false" are accepted too (some models write it that way,
         * and the meaning is clear). Other forms (other strings, numbers, arrays, objects) cannot be recognised and return null.
         * It leans to the strict side: if the string "true" were taken as not flagged, it would be accepted even when "sensitive-category inference" is off and stored as not sensitive.
         */
        private fun flag(e: JsonElement?): Boolean? = when {
            e == null || e is JsonNull -> false
            e is JsonPrimitive -> when (e.content.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }

        /** One with `topic` or `new` is a topic. */
        private fun signalShaped(o: JsonObject) = present(o, "topic") || present(o, "new")

        /** One with `type` or `relation` and without `topic` / `new` is a contact. */
        private fun contactShaped(o: JsonObject) = !signalShaped(o) && (present(o, "type") || present(o, "relation"))

        /**
         * The items in the reply, sorted into two piles, topics and contacts. Only the last value the model gave is accepted ([ReplyJson.ending]):
         * - Ending with an object: it must have a `signals` and / or `contacts` array (if neither is an array it cannot be read).
         * - Ending with an array: the same model sometimes leaves out the outer layer and gives `[{...},{...}]` directly; the items inside are sorted by field.
         * - A reply that does not end with JSON cannot be read (the whole batch fails): if we fell back to looking for "the last object with `signals`", then when the model repeats a piece of JSON written in a notification
         *   and adds a sentence after it, the repeated piece would be taken as the conclusion. What the prompt asks for is JSON only anyway.
         * Anything beyond [ReplyJson.MAX_CHARS] is not read. In all of these forms items are sorted by field (see [signalShaped], [contactShaped]);
         * one that looks like neither stays in the original pile and is recorded as bad by validation. null if it cannot be read.
         */
        private fun itemsOf(raw: String): Pair<List<JsonElement>, List<JsonElement>>? {
            if (raw.length > ReplyJson.MAX_CHARS) return null
            val text = ReplyJson.normalise(raw)
            val (sig, con) = when (val end = ReplyJson.ending(text)) {
                is ReplyJson.Ending.Value -> when (val v = end.element) {
                    is JsonArray -> v.filterNot { it is JsonObject && contactShaped(it) } to v.filter { it is JsonObject && contactShaped(it) }
                    is JsonObject -> {
                        val s = v.field("signals") as? JsonArray
                        val c = v.field("contacts") as? JsonArray
                        if (s == null && c == null) return null
                        s.orEmpty().toList() to c.orEmpty().toList()
                    }
                    else -> return null
                }
                ReplyJson.Ending.GaveUp, ReplyJson.Ending.None -> return null
            }
            val sigItems = sig.filterNot { it is JsonObject && contactShaped(it) } + con.filter { it is JsonObject && signalShaped(it) }
            val conItems = con.filterNot { it is JsonObject && signalShaped(it) } + sig.filter { it is JsonObject && contactShaped(it) }
            return sigItems to conItems
        }
    }
}
