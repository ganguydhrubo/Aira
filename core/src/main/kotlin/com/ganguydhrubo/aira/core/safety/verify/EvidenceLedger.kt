package com.ganguydhrubo.aira.core.safety.verify

import com.ganguydhrubo.aira.core.screen.observation.InputHints
import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.run.record.Redactor

/**
 * Everything the assistant actually read in one task (the evidence ledger): screen reads, web pages, command output and files read, facts in tool results.
 * The runtime verifier and the evaluation check use the same ledger and the same picking rule ([forAnswer]), so the two never look at different things.
 *
 * - Redacted before entering the ledger ([Redactor.evidence]), each entry cut short by its source; the same original text is kept only once, the latest (its origin is updated).
   Text in input fields read after a takeover that the assistant did not type (the user filled it in during the takeover) is not recorded; lines in command output that appear verbatim in the command itself (echo) are not recorded.
 * - The total has a cap ([capChars]): when exceeded, the earliest is dropped first. This is a memory safety cap that normal tasks never reach.
 * - Entries handed to the check ([forAnswer]): every entry that holds some fact from the answer (none is dropped), the latest entry for each app or web address that these entries and the answer mention
   (later reads may contradict the answer), and the [RECENT] most recently read. Ordered by when read. The code's check looks at the full text of these entries;
   the verifier model sees only their excerpts ([excerpt]: the lines that match facts and a few lines around them, with a cap on total characters), with their origin (which step, which kind of source, which app or web address, the page title).
   Picking only decides what is shown; the checking rule ([Grounding]) is unchanged: what was never read is not in the ledger, and no amount of picking can prove it.
 * - Text the assistant typed into an input field does not testify for the answer: the text in that input field, and suggestion lines starting with that text while the field still has focus, are removed when picking;
   a result title that happens to equal the search term is kept. Where it is unknown which are input fields (old records), a line equal to the typed text is removed.
 */
class EvidenceLedger(private val capChars: Int = STORE_CHARS) {
    private val entries = ArrayDeque<Observation>()
    private val typed = mutableSetOf<String>()
    private var total = 0
    private var seq = 0
    private var afterTakeover = false

    val all: List<Observation> get() = entries.toList()
    val isEmpty: Boolean get() = entries.isEmpty()

    /**
     * Records one observation; one that is empty after redaction and clipping is not recorded; returns the recorded one (with id, step and time filled in; [step] and [atMs] are for now).
     * [Observation.inputs] is the text in the input fields at that read; [Observation.authored] is something the assistant wrote itself (a command it ran): lines that appear verbatim in it are echo and are not recorded.
     */
    fun add(o: Observation, step: Int = o.step, atMs: Long = o.atMs): Observation? {
        val ins = o.inputs?.names?.map(::norm)?.filter { it.isNotEmpty() }
        var lines = Redactor.evidence(o.text).lines()
        // Text the user filled in themselves during a takeover (not typed by the assistant in the input field) is not kept
        if (afterTakeover && ins != null) lines = lines.filterNot { l -> norm(l).let { n -> n in ins && typed.none { it in n } } }
        o.authored?.let(::norm)?.takeIf { it.isNotEmpty() }?.let { a -> lines = lines.filterNot { l -> norm(l).let { it.isNotEmpty() && it in a } } }
        val t = clip(o.kind, lines.joinToString("\n"))
        if (t.isBlank()) return null
        val place = o.place?.let { it.copy(name = Redactor.evidence(it.name)) }
        // The echo is already removed; the recorded entry no longer carries what the assistant wrote itself
        return insert(o.copy(text = t, place = place, step = step, atMs = atMs, id = ++seq, authored = null,
            inputs = ins?.let { InputHints(it, o.inputs.focused?.let(::norm)?.takeIf { f -> f.isNotEmpty() }) },
            title = o.title?.let(Redactor::evidence)?.takeIf { it.isNotBlank() }))
    }

    /**
     * Puts back an observation recorded at runtime exactly as it was (observed in the run record: already redacted, clipped, echo removed, with the id from then):
     * no more filtering, only removes the same older entry and keeps to the total cap as at recording time. Used to rebuild the ledger offline, the same as the runtime ledger.
     */
    fun restore(o: Observation): Observation {
        seq = maxOf(seq, o.id)
        return insert(o)
    }

    private fun insert(stored: Observation): Observation {
        entries.indexOfFirst { it.text == stored.text && it.place == stored.place }.takeIf { it >= 0 }?.let { total -= entries.removeAt(it).text.length }
        entries.addLast(stored)
        total += stored.text.length
        while (total > capChars && entries.size > 1) total -= entries.removeFirst().text.length
        return stored
    }

    /** This original text (redacted and clipped as at recording time) is already in the ledger. */
    fun has(kind: ObsKind, text: String): Boolean = clip(kind, Redactor.evidence(text)).let { t -> entries.any { it.text == t } }

    /** Text the assistant typed with type_text; only those not in a password field are recorded. */
    fun noteTyped(text: String) {
        norm(text).takeIf { it.isNotEmpty() }?.let { typed += it }
    }

    /** Handed to the user for a takeover: afterwards, text in input fields on screen reads that the assistant did not type no longer enters the ledger. */
    fun noteTakeover() {
        afterTakeover = true
    }

    /** A copy of the same ledger (used when the ledger is handed to the verifier at runtime; later screen reads do not affect this one). */
    fun copy(): EvidenceLedger = EvidenceLedger(capChars).also { c ->
        c.entries.addAll(entries); c.typed.addAll(typed); c.total = total; c.seq = seq; c.afterTakeover = afterTakeover
    }

    /** Entries handed to the check: see the class description. Each has input echo removed; those with no text left after that are not chosen. */
    fun forAnswer(goal: String, answer: String): List<Observation> {
        val cands = entries.mapNotNull(::withoutEcho)
        val holds = cands.indices.filter { i -> Grounding.check(goal, answer, listOf(cands[i].text)).let { it.claims.size > it.unmatched.size } }
        val said = (goal + "\n" + answer).lowercase()
        val places = holds.mapNotNull { cands[it].where } + cands.mapNotNull { it.where }.filter { w -> placeNames(w).any { it in said } }
        val latest = places.distinct().map { w -> cands.indexOfLast { it.where == w } }
        val recent = (cands.size - RECENT until cands.size).filter { it >= 0 }
        return (holds + latest + recent).distinct().sorted().map { cands[it] }
    }

    /** The id of the most recently recorded entry (0 if none yet); with [readSince] it tells whether anything was read again after some moment. */
    val lastId: Int get() = seq

    /** Something was read after id [id] (screen, web, command output and files; facts reported by tools do not count as reads). */
    fun readSince(id: Int): Boolean = entries.any { it.id > id && it.kind != ObsKind.Fact }

    /** The entries in which the facts in the answer match (input echo removed, in order read); empty when the answer has no fact to check. The sources of the answer are found with it. */
    fun supporting(goal: String, answer: String): List<Observation> =
        entries.mapNotNull(::withoutEcho).filter { e -> Grounding.check(goal, answer, listOf(e.text)).let { it.claims.size > it.unmatched.size } }

    private fun withoutEcho(e: Observation): Observation? {
        if (typed.isEmpty() || e.kind != ObsKind.Read) return e
        val lines = e.text.lines()
        val ins = e.inputs?.names
        val kept = if (ins == null) lines.filterNot { norm(it) in typed } else {
            // Input fields holding the typed text, one line removed for each (a result title with the same text is kept)
            val left = ins.filter { n -> typed.any { it in n } }.groupingBy { it }.eachCount().toMutableMap()
            // A focused input field holds the typed text: longer lines that start with that text are suggestions
            val suggesting = e.inputs?.focused?.let { f -> typed.filter { it in f } }.orEmpty()
            lines.filterNot { l ->
                val n = norm(l)
                val k = left[n] ?: 0
                if (k > 0) { left[n] = k - 1; true } else n !in ins && suggesting.any { n.startsWith(it) && n.length > it.length }
            }
        }
        return if (kept.size == lines.size) e else kept.joinToString("\n").takeIf { it.isNotBlank() }?.let { e.copy(text = it) }
    }

    companion object {
        /** Safety cap on the total characters of the ledger. */
        const val STORE_CHARS = 400_000
        /** Target cap on the total characters of excerpts handed to the verifier model (entries holding answer facts are never dropped; each is shortened further when they do not fit). */
        const val EXCERPT_CHARS = 6_000
        /** How many lines before and after a line that matches a fact are kept in an excerpt (reduced step by step to 0 when they do not fit). */
        const val EXCERPT_CONTEXT = 2
        /** Entries with no matching fact (the latest at some place, the most recently read) get only this many leading characters. */
        const val HEAD_CHARS = 600
        /** At least this many characters are kept for each excerpt when they do not fit. */
        const val MIN_EXCERPT = 300
        /** How many of the most recent entries are handed to the check. */
        const val RECENT = 1
        /** Each screen read, web page or reply from another AI is at most this many characters. */
        const val READ_CHARS = 6_000
        /** Each command output, file content or tool fact is at most this many characters (cut from the middle, keeping head and tail). */
        const val OUTPUT_CHARS = 4_000

        private val WS = Regex("\\s+")
        private fun norm(s: String) = s.replace(WS, "")
        private val PLACE_SPLIT = Regex("[^\\p{L}\\p{N}]+")
        private val PLACE_NOISE = setOf("com", "cn", "net", "org", "www", "http", "https", "android", "app", "html", "m")

        /** Words in an app or web address that can be mentioned in the goal or answer (package name and domain segments; ones too short or too common do not count). */
        private fun placeNames(where: String): List<String> =
            where.lowercase().split(PLACE_SPLIT).filter { it.length >= 3 && it !in PLACE_NOISE }

        /**
         * The excerpt shown to the verifier model: the [hits] lines of [text] and [context] lines before and after each; where lines are left out a line "[N lines omitted]" is written; when there are no matching lines
         * (or [withHead]) the first [HEAD_CHARS] characters are also given.
         * [cap] is the most characters for this entry (cut by line; the cut part is marked the same way).
         */
        fun excerpt(text: String, hits: Set<Int>, context: Int, cap: Int = Int.MAX_VALUE, withHead: Boolean = false): String {
            val ls = text.lines()
            var size = 0
            val head = ls.indices.takeWhile { i -> (size < HEAD_CHARS).also { size += ls[i].length + 1 } }.toSet()
            val near = hits.flatMap { h -> (h - context)..(h + context) }.filter { it in ls.indices }.toSet()
            val keep = if (hits.isEmpty() || withHead) head + near else near
            val out = StringBuilder()
            var skipped = 0
            fun flush() { if (skipped > 0) { out.append("[$skipped lines omitted]\n"); skipped = 0 } }
            var room = cap
            for (i in ls.indices) {
                if (i !in keep || room <= 0) { skipped++; continue }
                flush()
                val l = ls[i]
                if (l.length <= room) { out.append(l).append('\n'); room -= l.length + 1 }
                else { out.append(l.take(room)).append("[${l.length - room} more characters omitted from this line]\n"); room = 0 }
            }
            flush()
            return out.toString().trimEnd()
        }

        private fun clip(kind: ObsKind, t: String): String = when (kind) {
            ObsKind.Read, ObsKind.Reply, ObsKind.UserSaid, ObsKind.Attachment -> t.take(READ_CHARS)
            ObsKind.Output, ObsKind.Fact ->
                if (t.length <= OUTPUT_CHARS) t else t.take(OUTPUT_CHARS * 3 / 4) + "\n...(middle omitted)...\n" + t.takeLast(OUTPUT_CHARS / 4)
        }
    }
}
