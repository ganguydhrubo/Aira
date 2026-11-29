package com.ganguydhrubo.aira.core.proactive

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Dedup: for each notification key remembers the seen post time and the time of the newest message seen, keeping [capacity] keys by most recent use.
 * An ordinary notification is judged by (key, post time); a conversation-style notification counts as new only for a message newer than the last one seen.
 * Only times are remembered, never notification content; keys are not stored verbatim either: a key carries a tag chosen by the posting app (may contain a conversation identifier),
 * and what is in memory and what [encode] writes is only the first [ID_HEX] hex digits of the key's SHA-256 ([idOf]), so what is on disk cannot be reversed to the original key.
 *
 * A message's time is filled in by the posting app and cannot be fully trusted ([trusted]): if only time were looked at, one filled in with the future would be recorded as the watermark as is, and real new messages afterwards would always be "older";
 * ones all filled with 0, or several crowded into the same millisecond, would also never count as new later on. So times that cannot be trusted do not enter the watermark, and when there is earlier content to compare, content is compared:
 * whether this time's messages contain any not seen last time. The fingerprint of each message is only in memory (not stored: what is stored was promised to be times only),
 * so the first time after a process restart there is nothing to compare, only time can be looked at — and if the time cannot be trusted that time either, it counts as seen.
 */
class NoticeDedup(private val capacity: Int = DEFAULT_CAPACITY) {
    /** [sigs] are the fingerprints of the messages seen last time (in memory only, none when read back). */
    private data class Seen(val postedAtMs: Long, val lastMessageAtMs: Long, val sigs: Set<Long>? = null)

    /** The messages in the accepted notification seen for the first time now (oldest to newest); empty when it is not conversation-style. */
    class Admitted(val newMessages: List<NoticeMessage>)

    private val seen = object : LinkedHashMap<String, Seen>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Seen>) = size > capacity
    }

    /** Whether [record] has new content; if so it is recorded and true is returned. */
    fun accept(record: NoticeRecord): Boolean = admit(record) != null

    /** If [record] has new content it is recorded, and says which of its messages were seen for the first time now; null when there is no new content. */
    @Synchronized fun admit(record: NoticeRecord): Admitted? {
        val id = idOf(record.key)
        val before = seen[id]
        if (!record.conversation || record.messages.isEmpty()) {
            val fresh = before == null || record.postedAtMs != before.postedAtMs
            // The fingerprints of last time's messages are kept: this time simply carried no messages (or all empty), and next time, if it carries some, there should still be something to compare
            if (fresh) seen[id] = Seen(record.postedAtMs, before?.lastMessageAtMs ?: Long.MIN_VALUE, before?.sigs)
            return if (fresh) Admitted(emptyList()) else null
        }
        // The recorded watermark is later than this notification's post time: it cannot be real, treat it as none
        val mark = before?.lastMessageAtMs?.takeIf { trusted(it, record.postedAtMs) || it < 1 } ?: Long.MIN_VALUE
        val sigs = record.messages.map(::fingerprint)
        val known = before?.sigs
        val new = when {
            before == null -> record.messages
            // There is earlier content to compare: messages this time that were not seen last time (an app that only pushes the oldest few out of the list, or fills in wrong times, cannot cause an error)
            known != null -> record.messages.filterIndexed { i, _ -> sigs[i] !in known }
            // First time after a restart: only time can be looked at, and only a trusted time counts
            else -> record.messages.filter { trusted(it.atMs, record.postedAtMs) && it.atMs > mark }
        }
        val newest = record.messages.filter { trusted(it.atMs, record.postedAtMs) }.maxOfOrNull { it.atMs }
        val fresh = before == null || new.isNotEmpty()
        // Even when not new, record this time's content: only then is there something to compare next time
        seen[id] = Seen(if (fresh) record.postedAtMs else before!!.postedAtMs, maxOf(newest ?: Long.MIN_VALUE, mark), sigs.toSet())
        return if (fresh) Admitted(new) else null
    }

    @Synchronized fun clear() = seen.clear()

    @Synchronized fun size(): Int = seen.size

    /** `{"v":2,"seen":[[key id, post time, newest message time], …]}`, oldest to newest. */
    @Synchronized fun encode(): String = JsonObject(mapOf(
        "v" to JsonPrimitive(FORMAT),
        "seen" to JsonArray(seen.map { (id, v) ->
            JsonArray(listOf(JsonPrimitive(id), JsonPrimitive(v.postedAtMs), JsonPrimitive(v.lastMessageAtMs)))
        }),
    )).toString()

    companion object {
        const val DEFAULT_CAPACITY = 500
        /** The stored format version; one that is not this version is read as empty. */
        const val FORMAT = 2
        const val ID_HEX = 16
        private const val HEX = "0123456789abcdef"

        /** The notification key's id: the first [ID_HEX] hex digits, lowercase, of the UTF-8 SHA-256. Hex is written by hand, not with HexFormat which only exists from Android 34. */
        fun idOf(key: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            return buildString(ID_HEX) {
                for (i in 0 until ID_HEX / 2) {
                    val b = digest[i].toInt() and 0xff
                    append(HEX[b ushr 4]); append(HEX[b and 0x0f])
                }
            }
        }

        private fun isId(s: String) = s.length == ID_HEX && s.all { it in HEX }

        /** A message's time may be this much later than the notification's post time: the posting server's clock being a bit ahead of the phone is common. */
        const val CLOCK_SKEW_MS = 2 * 60_000L

        /**
         * Whether the time carried by the message itself ([atMs], filled in by the posting app) can be trusted: it must be between 1 and the post time recorded by the system ([postedAtMs]),
         * a little later ([CLOCK_SKEW_MS]) also counts. Ones not filled in, filled with 0, or much later than the post time (filled wrongly or deliberately set in the future) cannot be trusted.
         * The notification log also uses this to time its entries.
         */
        fun trusted(atMs: Long, postedAtMs: Long): Boolean = atMs in 1..postedAtMs + CLOCK_SKEW_MS

        /** A message's fingerprint (who said it, what, at what time): first 8 bytes of SHA-256. Used only to compare "seen last time or not" in memory. */
        private fun fingerprint(m: NoticeMessage): Long {
            val d = MessageDigest.getInstance("SHA-256").digest((m.sender.orEmpty() + "\u0000" + m.text + "\u0000" + m.atMs).toByteArray(Charsets.UTF_8))
            var out = 0L
            for (i in 0 until 8) out = (out shl 8) or (d[i].toLong() and 0xff)
            return out
        }

        /** Reads back the result of [encode]; anything unreadable (corrupted, another format version, an id that does not look like an id) is read as empty. */
        fun decode(text: String?, capacity: Int = DEFAULT_CAPACITY): NoticeDedup {
            val d = NoticeDedup(capacity)
            if (text.isNullOrBlank()) return d
            runCatching {
                val o = Json.parseToJsonElement(text).jsonObject
                require(o.getValue("v").jsonPrimitive.int == FORMAT)
                val entries = o.getValue("seen").jsonArray.map { e ->
                    val a = e.jsonArray
                    val id = a[0].jsonPrimitive.content
                    require(a[0].jsonPrimitive.isString && isId(id))
                    id to Seen(a[1].jsonPrimitive.long, a[2].jsonPrimitive.long)
                }
                entries.forEach { (k, v) -> d.seen[k] = v }
            }.onFailure { d.seen.clear() }
            return d
        }
    }
}
