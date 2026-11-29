package com.ganguydhrubo.aira.core.screen.map

/** Result of recognising a screen: which screen it was recognised as [id], the confidence [confidence], and which skeleton anchors matched [matched]. */
data class Recognition(val id: String, val confidence: Double, val matched: Set<String>)

/**
 * Screen recognition: a pure function with zero model calls. Given the skeleton text set [texts] of the current screen (using the same rule as `RouteAnchors.texts`:
 * numbers removed, list content removed, input fields removed, text typed by the user removed), find the most similar screen in [nodes].
 *
 * Ranking uses a single score folded from `(overlap count, coverage, rarity)`: `confidence = coverage x mean rarity`.
 * coverage = |S ∩ anchors| / |anchors|; rarity = Σ 1/max(1, number of screens this text appeared in).
 * "OK/Back" are everywhere, and rarity pushes the confidence below the threshold -> if unsure it returns null and does not guess (design D2).
 */
object ScreenRecognizer {
    fun identify(texts: Set<String>, nodes: List<ScreenNode>, confidenceMin: Double = 0.5): Recognition? {
        if (nodes.isEmpty() || texts.isEmpty()) return null
        // In how many screens' anchors each skeleton text appeared (document frequency)
        val df = nodes.flatMap { it.anchors.keys }.groupingBy { it }.eachCount()

        var best: ScreenNode? = null
        var bestScore = -1.0
        var bestMatched: Set<String> = emptySet()
        var bestOverlap = 0

        for (node in nodes) {
            if (node.anchors.isEmpty()) continue
            val matched = node.anchors.keys.filterTo(linkedSetOf()) { it in texts }
            if (matched.isEmpty()) continue
            val coverage = matched.size.toDouble() / node.anchors.size
            val rarityMean = matched.sumOf { 1.0 / maxOf(1, df[it] ?: 1) } / matched.size
            val score = coverage * rarityMean
            // On equal scores take the one with more overlaps
            if (score > bestScore || (score == bestScore && matched.size > bestOverlap)) {
                best = node
                bestScore = score
                bestMatched = matched
                bestOverlap = matched.size
            }
        }

        val node = best ?: return null
        if (bestScore < confidenceMin) return null
        return Recognition(node.id, bestScore, bestMatched)
    }
}
