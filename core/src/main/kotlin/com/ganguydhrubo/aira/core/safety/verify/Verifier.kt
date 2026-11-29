package com.ganguydhrubo.aira.core.safety.verify

import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelJson
import com.ganguydhrubo.aira.core.model.ModelJson.field
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import com.ganguydhrubo.aira.core.screen.vision.ImageOps
import com.ganguydhrubo.aira.core.screen.vision.ModelImage

/**
 * What the check compares against: [items] are the facts that should be visible once the job is done; [kind] is read / irreversible (something that cannot be taken back was done: send, submit, order, delete, pay).
 * [fallback] means no separate criteria were listed and [items] is just the user's own words (always the case on the task path, to save one model call).
 */
data class Criteria(val items: List<String>, val kind: String, val fallback: Boolean) {
    companion object {
        /** Criteria used on the task path: the user's own words. */
        fun of(goal: String, irreversible: Boolean) = Criteria(listOf(goal), if (irreversible) "irreversible" else "read", fallback = true)
    }
}

enum class Verdict(val wire: String) { Pass("pass"), Fail("fail"), CannotVerify("cannot_verify") }

/** Result of checking one criterion; [status] is met / unmet / unknown, [quote] is the screen text that supports it. */
data class CriterionCheck(val criterion: String, val status: String, val quote: String?)

/**
 * [groundedBy] is "image": the only thing missing from the text evidence is on-screen state (a quote with no digits), and the verifier that saw the screenshot passed it;
 * the run record tells this apart from a pass verified by text. [notFound] are the answer facts the backstop found in no evidence source.
 */
data class Verification(
    val verdict: Verdict,
    val checks: List<CriterionCheck>,
    val reason: String,
    val groundedBy: String? = null,
    val notFound: List<String> = emptyList(),
) {
    /** The criteria not met; when the verifier says fail without naming one, the reason it gave. */
    val unmet: List<String>
        get() = checks.filter { it.status == "unmet" }.map { it.criterion }.ifEmpty { if (verdict == Verdict.Fail) listOf(reason) else emptyList() }
}

/**
 * Evidence handed to the verifier. [fresh] is a fresh look taken after the answer by the capability most recently in use ([com.ganguydhrubo.aira.core.capability.Capability.freshLook]:
 * the UI state, the start of a page body...), [freshImage] is the screen at that same moment (only when an image is attached);
 * [ledger] is every observation read in this task (the evidence ledger, see [EvidenceLedger]; the relevant entries are picked per answer),
 * [actions] is the short action list ("step 3 tap(Search) took effect").
 * [protected] means the page is protected from screenshots right now. [appOpened] false means no app was opened successfully in this task.
 */
class Evidence(
    val fresh: List<Observation>,
    val freshImage: ByteArray?,
    val ledger: EvidenceLedger,
    val actions: List<String>,
    val protected: Boolean,
    val appOpened: Boolean = true,
    /** How each takeover ended, not scrolled out with the action list (skipped or timed out means the user did not handle it). */
    val takeovers: List<String> = emptyList(),
    /** Facts given by the user: memory search results, answers to questions asked in this task. */
    val userFacts: List<String> = emptyList(),
    /** Runtime clock: the time and zone at the moment of checking. Dates written next to "tomorrow" or "Sunday" in the answer body are checked against it (see [Grounding.check]). */
    val nowMs: Long = System.currentTimeMillis(),
    val zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
) {
    /** The date on the runtime clock. */
    val today: java.time.LocalDate get() = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()

    /** The text of the fresh look, one segment per observation. */
    val freshText: String get() = fresh.joinToString("\n") { it.text }

    /** No app opened and no screen, page or command output read: the answer can only rest on the conversation or common sense, with nothing to compare against. */
    val nothingRead: Boolean get() = !appOpened && !protected && freshText.isBlank() && ledger.isEmpty && userFacts.isEmpty()

    /** The text of some kinds of observation in the ledger, in the order read (for looking at what the ledger recorded). */
    fun read(vararg kinds: ObsKind): List<String> = ledger.all.filter { it.kind in kinds }.map { it.text }

    /** All the text the answer can be compared with, one read per source: the fresh look, the ledger entries chosen by [chosen] (full text), each user-provided fact. */
    fun sources(chosen: List<Observation>): List<String> =
        (listOf(freshText) + chosen.map { it.text } + userFacts).filter { it.isNotBlank() }
}

/**
 * Independent check of the final answer before it is handed over (only asked for when something irreversible or outward-facing was done, or when the literal check finds a mismatch, see AnswerReview): a new model call, with no tools and none of the working model's history, seeing only the goal, criteria, answer and evidence.
 * Uses [visionModel] with the image when there is a screenshot and a vision model is configured, otherwise [textModel].
 * Division of labour: the code backstop ([Grounding]) checks only the literal text. If the model says pass but a concrete fact in the answer (a quote, a number with a unit, an id, a date) is not in the evidence text
 * -> cannot_verify; with a screenshot attached, if the only things not found are on-screen states -> pass, recorded as verified by image. Whether a value belongs to the thing the answer says
 * (which page, which product, which row) is for the verifier model to judge: the ledger entries handed to it are excerpts ([EvidenceLedger.excerpt]) with their origin.
 * An error or an unparseable reply -> cannot_verify; a timeout is relaxed by how much evidence there is ([timeoutMs]), and after a timeout the evidence is trimmed and asked once more, and only a second timeout gives cannot_verify.
 * A task that read nothing ([Evidence.nothingRead]) has nothing to compare with, so this backstop is skipped and the verifier is only told that nothing was read, and judges whether the answer is on topic.
 */
class Verifier(
    private val textModel: ChatModel,
    private val visionModel: ChatModel?,
    /** Images are sent in the common encoding of [ModelImage]; sent as they are when null. */
    private val ops: ImageOps? = null,
) {
    /** Worth attaching the screen only when there is a vision model. */
    val wantsImage: Boolean get() = visionModel != null

    /**
     * [earlierGoals] are what the user said in earlier turns of this conversation (the user's words only, nothing from the working model), used to resolve references in follow-ups.
     * The goal, answer, screen reads and action list are untrusted material, packed into one JSON object, so a newline inside them cannot forge a new section.
     */
    suspend fun verify(goal: String, criteria: Criteria, answer: String, evidence: Evidence, earlierGoals: List<String> = emptyList()): Verification {
        val chosen = evidence.ledger.forAnswer(goal, answer)
        val reads = evidence.sources(chosen)
        if (evidence.protected && reads.isEmpty()) return cannot("The result page is protected from screenshots by the system, so the screen cannot be seen and nothing can be verified")
        val image = evidence.freshImage?.takeIf { visionModel != null && !evidence.protected }
        val model = if (image != null) visionModel!! else textModel
        val v = when (val first = ask(model, goal, criteria, answer, evidence, chosen, EvidenceLedger.EXCERPT_CHARS, earlierGoals, image)) {
            is Asked.Done -> first.v
            is Asked.Failed -> return cannot(first.reason)
            // Long tasks with lots of evidence can time out: trim and ask once more
            Asked.TimedOut -> when (val second = ask(model, goal, criteria, answer, trimmed(evidence), chosen, TRIM_EXCERPT_CHARS, earlierGoals, image)) {
                is Asked.Done -> second.v
                is Asked.Failed -> return cannot(second.reason)
                Asked.TimedOut -> return cannot("Verification timed out")
            }
        }
        return when (v.verdict) {
            Verdict.Pass -> when {
                // A pass that did not check every criterion one by one does not count
                v.checks.size < criteria.items.size -> v.copy(verdict = Verdict.CannotVerify, reason = NOT_EVERY_CRITERION)
                evidence.nothingRead -> v
                else -> backstop(v, goal, answer, reads, imageSent = image != null, evidence.today)
            }
            // A follow-up with no criteria listed can only be compared with a bare phrase, so a fail is not reliable
            Verdict.Fail -> if (criteria.fallback && earlierGoals.isNotEmpty()) v.copy(verdict = Verdict.CannotVerify, reason = FOLLOW_UP_UNCLEAR)
                else if (v.reason.isBlank()) v.copy(reason = FAIL_WITHOUT_REASON) else v
            Verdict.CannotVerify -> v
        }
    }

    private fun cannot(reason: String) = Verification(Verdict.CannotVerify, emptyList(), reason)

    private sealed interface Asked {
        class Done(val v: Verification) : Asked
        class Failed(val reason: String) : Asked
        data object TimedOut : Asked
    }

    private suspend fun ask(
        model: ChatModel, goal: String, criteria: Criteria, answer: String, evidence: Evidence, chosen: List<Observation>, budget: Int,
        earlierGoals: List<String>, image: ByteArray?,
    ): Asked {
        val body = request(goal, criteria, answer, evidence, excerpts(goal, answer, chosen, budget, evidence.today), earlierGoals)
        val parts = listOfNotNull(Part.Text(body), image?.let { ModelImage.part(it, ops) })
        var unparsed = false
        return try {
            withTimeoutOrNull(timeoutMs(body.length, if (image != null) 1 else 0)) {
                // The reply is parsed leniently; if unreadable, ask once more for JSON only; only then is it unparseable
                ModelJson.completeParsed(model, PROMPT, listOf(Message(Role.User, parts, Author.Aira)), ::parse).also { unparsed = it == null }
            }?.let { Asked.Done(it) } ?: if (unparsed) Asked.Failed("The verifier's reply could not be parsed") else Asked.TimedOut
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Asked.Failed("Verifier error: ${e.message ?: e::class.simpleName}")
        }
    }

    /** The trimmed evidence used for the retry after a timeout: the current screen and screenshot are kept, only the latest actions, each segment cut short; excerpts of ledger entries use a smaller character cap ([TRIM_EXCERPT_CHARS]). */
    private fun trimmed(e: Evidence) = Evidence(
        trimmedFresh(e.fresh), e.freshImage, e.ledger,
        e.actions.takeLast(TRIM_ACTIONS), e.protected, e.appOpened, e.takeovers,
        e.userFacts.map { it.take(TRIM_CHARS) }, e.nowMs, e.zone,
    )

    /** The fresh look is at most [TRIM_FRESH_CHARS] characters in total (cut in order). */
    private fun trimmedFresh(fresh: List<Observation>): List<Observation> {
        var room = TRIM_FRESH_CHARS
        return fresh.mapNotNull { o ->
            if (room <= 0) null else o.copy(text = o.text.take(room)).also { room -= it.text.length + 1 }
        }
    }

    private fun request(goal: String, c: Criteria, answer: String, e: Evidence, shown: List<Observation>, earlierGoals: List<String>): String {
        val material = buildJsonObject {
            put("goal", goal)
            if (earlierGoals.isNotEmpty()) put("earlierGoals", JsonArray(earlierGoals.map(::JsonPrimitive)))
            put("criteria", JsonArray(c.items.map(::JsonPrimitive)))
            if (c.fallback) put("criteriaNote", "No separate criteria were listed; criteria is just the user's own words, so check against the user's goal")
            put("kind", c.kind)
            put("answer", answer)
            put("freshLook", if (e.nothingRead) NOTHING_READ else freshShown(goal, answer, e).ifBlank { if (e.protected) "(page protected from screenshots, cannot be read)" else "(no text was read)" })
            put("ledger", JsonArray(shown.map { r ->
                buildJsonObject {
                    if (r.step > 0) put("step", r.step)
                    put("kind", r.kind.wire)
                    r.source?.let { put("source", it) }
                    r.where?.let { put("where", it) }
                    r.title?.let { put("title", it) }
                    put("text", r.text)
                }
            }))
            put("actions", JsonArray(e.actions.map(::JsonPrimitive)))
            if (e.takeovers.isNotEmpty()) put("takeovers", JsonArray(e.takeovers.map(::JsonPrimitive)))
            if (e.userFacts.isNotEmpty()) put("userFacts", JsonArray(e.userFacts.map(::JsonPrimitive)))
        }
        return "The material to check follows (JSON, see the system prompt for the fields):\n$material"
    }

    companion object {
        /** The check must not hold the task up: base wait time; with lots of evidence it is relaxed by [timeoutMs], at most [MAX_TIMEOUT_MS]. */
        const val TIMEOUT_MS = 60_000L
        const val MAX_TIMEOUT_MS = 150_000L
        private const val PER_IMAGE_MS = 20_000L
        private const val PER_KB_MS = 1_000L
        private const val TRIM_FRESH_CHARS = 6_000
        private const val TRIM_CHARS = 3_000
        private const val TRIM_ACTIONS = 10
        private const val TRIM_EXCERPT_CHARS = EvidenceLedger.EXCERPT_CHARS / 2
        /** When the fresh look is longer than this many characters, only an excerpt is given (the start and the lines that match facts in the answer). */
        private const val FRESH_CHARS = 4_000
        const val IMAGE = "image"

        /** Wait time grows with how much there is to read: 60 seconds base, plus extra per image and per KB of text, capped at 150 seconds. */
        fun timeoutMs(textChars: Int, images: Int): Long =
            minOf(MAX_TIMEOUT_MS, TIMEOUT_MS + images * PER_IMAGE_MS + textChars / 1024 * PER_KB_MS)
        const val NOT_IN_READS = "The basis of the answer cannot be found in the screens, web pages or command output that were read"
        const val NOT_EVERY_CRITERION = "The verifier did not check every criterion one by one"
        const val FAIL_WITHOUT_REASON = "The verifier decided the job was not done but did not say which criterion was not met"
        const val FOLLOW_UP_UNCLEAR = "This is a follow-up to earlier turns and no specific criteria could be listed, so the check is not reliable"
        const val NOTHING_READ = "No app was opened in this task and no material was read"
        const val TRUNCATED = "The answer rests on truncated text on screen (ending with ...), so only part was seen and it could not be fully verified"
        private val STATUSES = setOf("met", "unmet", "unknown")

        val PROMPT: String by lazy { Prompts.role("verifier") }

        /**
         * The ledger entries handed to the verifier model: each replaced with an excerpt ([EvidenceLedger.excerpt]); lines that match facts in the answer are always kept, and no entry is dropped.
         * First take lines before and after by [EvidenceLedger.EXCERPT_CONTEXT]; if the total exceeds [budget], reduce the lines before and after; if still over, cut each entry to its average share (at least [EvidenceLedger.MIN_EXCERPT] characters).
         */
        internal fun excerpts(goal: String, answer: String, chosen: List<Observation>, budget: Int, today: java.time.LocalDate? = null): List<Observation> {
            val hits = chosen.map { Grounding.hitLines(goal, answer, it.text, today) }
            for (ctx in EvidenceLedger.EXCERPT_CONTEXT downTo 0) {
                val ex = chosen.mapIndexed { i, r -> EvidenceLedger.excerpt(r.text, hits[i], ctx) }
                if (ex.sumOf { it.length } <= budget) return chosen.mapIndexed { i, r -> r.copy(text = ex[i]) }
            }
            val cap = maxOf(EvidenceLedger.MIN_EXCERPT, budget / chosen.size.coerceAtLeast(1))
            return chosen.mapIndexed { i, r -> r.copy(text = EvidenceLedger.excerpt(r.text, hits[i], 0, cap)) }
        }

        /** The fresh look handed to the verifier model: as is when short; when long, the start and the lines that match facts in the answer. */
        private fun freshShown(goal: String, answer: String, e: Evidence): String {
            val t = e.freshText
            if (t.length <= FRESH_CHARS) return t
            return EvidenceLedger.excerpt(t, Grounding.hitLines(goal, answer, t, e.today), 1, FRESH_CHARS, withHead = true)
        }

        /**
         * Backstop after the model says pass (rules in [Grounding.check]): checks only the literal text, not which thing a value belongs to. When the text does not match: with a screenshot attached and only on-screen states unmatched (quotes with no digits;
         * the quote also requires the rest of the answer to match in the text), a pass from a verifier that saw the image counts, recorded as verified by image; numbers and dates can be written as text, so a mismatch rejects them.
         * [today] is the date on the runtime clock (relative dates are resolved by it, see [Grounding.check]). Recomputing recorded runs offline uses it too.
         */
        internal fun backstop(v: Verification, goal: String, answer: String, screens: List<String>, imageSent: Boolean, today: java.time.LocalDate? = null): Verification {
            val g = Grounding.check(goal, answer, screens, today)
            val ok = when (g.found) {
                true -> true
                false -> false
                // The answer has nothing to check, or only numbers matched with no quote to locate by: at least one met quote must really be on screen
                null -> v.checks.any { it.status == "met" && it.quote != null && Grounding.quoteInReads(it.quote, screens) }
            }
            val missing = g.unmatched.map { it.text }
            val result = when {
                ok -> v
                imageSent && g.unmatched.all { it.visualOnly } && (g.anchored || g.unmatched.none { it.kind == Grounding.Kind.Quote }) ->
                    v.copy(groundedBy = IMAGE, notFound = missing)
                else -> v.copy(verdict = Verdict.CannotVerify, reason = NOT_IN_READS, notFound = missing)
            }
            // The basis is truncated text on screen (ending with ...): only part was seen, the full picture cannot be verified
            return if (result.verdict == Verdict.Pass && Grounding.builtOnTruncated(answer, screens)) result.copy(verdict = Verdict.CannotVerify, reason = TRUNCATED) else result
        }

        /**
         * The first readable JSON object in the reply (see [ModelJson]: tolerates code blocks, words before and after, key spellings); null when the verdict is missing or not recognised.
         * When the individual verdicts contradict the overall verdict, the individual ones count.
         */
        internal fun parse(text: String): Verification? {
            val obj = ModelJson.firstObject(text) ?: return null
            val verdict = when ((obj.field("verdict", "result", "conclusion") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
                "pass", "passed" -> Verdict.Pass
                "fail", "failed" -> Verdict.Fail
                "cannot_verify", "cannotverify", "unknown" -> Verdict.CannotVerify
                else -> return null
            }
            val checks = (obj.field("checks", "criteria_checks", "results") as? JsonArray).orEmpty().mapNotNull { c ->
                val o = c as? JsonObject ?: return@mapNotNull null
                val criterion = (o.field("criterion", "criteria", "item") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                val status = (o.field("status", "state") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf { it in STATUSES } ?: "unknown"
                val quote = (o.field("quote", "evidence") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
                CriterionCheck(criterion, status, quote)
            }
            val reason = (obj.field("reason", "explanation") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val effective = when {
                checks.any { it.status == "unmet" } -> Verdict.Fail
                verdict == Verdict.Pass && checks.any { it.status == "unknown" } -> Verdict.CannotVerify
                else -> verdict
            }
            return Verification(effective, checks, reason)
        }
    }
}

