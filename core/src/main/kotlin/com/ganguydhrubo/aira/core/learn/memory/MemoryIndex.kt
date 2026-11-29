package com.ganguydhrubo.aira.core.learn.memory

import kotlin.math.ln
import kotlin.math.max

/**
 * Local lexical tokenising: Han characters are taken as adjacent pairs (a single character is kept when it forms a word by itself), English and digits as lowercase words.
 * [withUnigrams] additionally yields each Han character on its own (for queries, so single-character search words can still match).
 */
object Tokenize {
    private val WORD = Regex("[A-Za-z0-9]+")

    fun terms(text: String, withUnigrams: Boolean = false): List<String> {
        val out = mutableListOf<String>()
        val han = StringBuilder()
        fun flushHan() {
            if (han.length == 1) out += han.toString()
            else {
                for (i in 0 until han.length - 1) out += han.substring(i, i + 2)
                if (withUnigrams) han.forEach { out += it.toString() }
            }
            han.clear()
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (isHan(c)) {
                han.append(c); i++; continue
            }
            flushHan()
            val m = WORD.matchAt(text, i)
            if (m != null) { out += m.value.lowercase(); i = m.range.last + 1 } else i++
        }
        flushHan()
        return out
    }

    internal fun isHan(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN

    internal fun isUnigram(term: String) = term.length == 1 && isHan(term[0])
}

/**
 * An inverted index is built from content + keywords, scored with BM25 (k1=1.2, b=0.75; a keyword's tf counts double).
 * With few memories IDF is smoothed as if there were at least [MIN_CORPUS] entries; otherwise with one or two memories nothing would pass the threshold.
 * Only "relevant" entries are returned: a search keyword matched, or at least two different query terms (pairs/words) hit,
 * or the only term that hit is present in just this one entry and is one of its search keywords.
 * Single characters take part in scoring only and do not count for these three judgements.
 */
class MemoryIndex(private val items: List<MemoryItem>) {
    private val docs: List<Map<String, Int>> = items.map { item ->
        val counts = HashMap<String, Int>()
        Tokenize.terms(item.content).forEach { counts.merge(it, 1, Int::plus) }
        // Single-character keywords are already split into single characters; multi-character keywords are not split further, so single-character noise cannot outweigh pair hits
        item.keywords.flatMap { Tokenize.terms(it) }.forEach { counts.merge(it, KEYWORD_TF, Int::plus) }
        counts
    }
    private val lengths = docs.map { d -> d.values.sum() }
    private val keywordTerms: List<Set<String>> = items.map { it.keywords.flatMap { k -> Tokenize.terms(k.lowercase()) }.toSet() }

    /** Sorted by score, highest first. */
    fun search(query: String, limit: Int, includePending: Boolean = false): List<Pair<MemoryItem, Double>> {
        val eligible = items.indices.filter { includePending || items[it].status == MemoryStatus.active }
        if (eligible.isEmpty() || limit <= 0) return emptyList()
        val corpus = max(eligible.size, MIN_CORPUS).toDouble()
        val avgLen = eligible.sumOf { lengths[it] }.toDouble() / eligible.size
        val q = query.lowercase()
        val terms = Tokenize.terms(q, withUnigrams = true).distinct().filter { it !in STOP_TERMS }
        if (terms.isEmpty()) return emptyList()
        val termSet = terms.toSet()
        val df = terms.associateWith { t -> eligible.count { t in docs[it] } }
        val idf = df.mapValues { (_, n) -> ln(1 + (corpus - n + 0.5) / (n + 0.5)) }

        return eligible.mapNotNull { i ->
            val doc = docs[i]
            val matched = terms.filter { it in doc }
            if (matched.isEmpty()) return@mapNotNull null
            val multi = matched.filterNot(Tokenize::isUnigram)
            val keywordHit = items[i].keywords.any { kw ->
                val k = kw.lowercase()
                val kt = Tokenize.terms(k)
                q.contains(k) || (kt.isNotEmpty() && kt.all { it in termSet })
            }
            // Only one term hit: that term must be present in this entry alone and be one of its keywords (a common word hitting does not count)
            val relevant = keywordHit || multi.size >= 2 ||
                (multi.size == 1 && df.getValue(multi.single()) == 1 && multi.single() in keywordTerms[i])
            if (!relevant) return@mapNotNull null
            val norm = K1 * (1 - B + B * lengths[i] / avgLen.coerceAtLeast(1.0))
            val score = matched.sumOf { t ->
                val tf = doc.getValue(t)
                idf.getValue(t) * tf * (K1 + 1) / (tf + norm)
            }
            items[i] to score
        }.sortedByDescending { it.second }.take(limit)
    }

    private companion object {
        const val K1 = 1.2
        const val B = 0.75
        const val KEYWORD_TF = 2
        const val MIN_CORPUS = 50
        // Applies to query terms only: spoken filler words appear in almost every sentence and cannot make an entry relevant on their own
        val STOP_TERMS = setOf(
            "the", "and", "for", "you", "please", "help", "give", "me", "my", "this", "that", "can", "one", "user",
            "today", "now", "what", "how", "some", "look", "our", "we",
        )
    }
}
