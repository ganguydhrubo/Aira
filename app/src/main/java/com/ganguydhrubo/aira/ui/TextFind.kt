package com.ganguydhrubo.aira.ui

/** In-page find counts at most this many matches and marks only this many when displayed: more than that cannot be looked at one by one anyway. */
internal const val FIND_LIMIT = 1000

/**
 * In-page find: finds every occurrence of [query] in [text], ignoring case, up to [limit] occurrences.
 * Returned positions are in order of appearance, and two adjacent occurrences are not merged (for example, searching "aa" in "aaaa" gives two).
 * An empty query finds nothing -- otherwise every position would count as a match, which is meaningless.
 */
internal fun findRanges(text: CharSequence, query: String, limit: Int = Int.MAX_VALUE): List<IntRange> {
    if (query.isEmpty() || limit <= 0) return emptyList()
    val found = ArrayList<IntRange>()
    var from = 0
    while (found.size < limit) {
        val at = text.indexOf(query, from, ignoreCase = true)
        if (at < 0) break
        found += at until at + query.length
        from = at + query.length
    }
    return found
}
