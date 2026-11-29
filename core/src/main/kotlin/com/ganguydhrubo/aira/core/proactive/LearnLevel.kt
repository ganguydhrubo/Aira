package com.ganguydhrubo.aira.core.proactive

/**
 * Confidence level of a source (app), set by the user per app:
 * - [Low]: only triage and remind, no summarising from it.
 * - [Mid]: summarised into topics, contacts and the day digest (default); brought into tasks only at the most aggressive level.
 * - [High]: what is summarised from it is brought into tasks once it reaches the threshold — at the balanced and aggressive levels (see [LearnLevel.intoTasks]).
 */
enum class SourceTier(val wire: String) {
    Low("low"), Mid("mid"), High("high");

    companion object {
        fun ofWire(s: String?): SourceTier? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * Aggressiveness: one master switch that sets a group of thresholds at once. [Conservative] brings nothing into tasks.
 * At any level, Aira never speaks up before the user taps, and never replies on the user's behalf.
 *
 * - [topicDays]: on how many different days a topic must appear to count as established.
 * - [surfaceCap]: how many different conversations per app per day may be reminded at most.
 * - [intoTasks]: which levels of source have what is summarised from them (established topics, contacts, sentences in the day digest) brought into tasks; empty means none.
 */
enum class LearnLevel(val wire: String, val topicDays: Int, val surfaceCap: Int, val intoTasks: Set<SourceTier>) {
    Conservative("conservative", topicDays = 2, surfaceCap = 10, intoTasks = emptySet()),
    Balanced("balanced", topicDays = 2, surfaceCap = 20, intoTasks = setOf(SourceTier.High)),
    Aggressive("aggressive", topicDays = 1, surfaceCap = Int.MAX_VALUE, intoTasks = setOf(SourceTier.Mid, SourceTier.High));

    /** At this level, whether this topic counts as established. */
    fun established(t: ObservedTopic): Boolean = t.days >= topicDays

    companion object {
        fun ofWire(s: String?): LearnLevel = entries.firstOrNull { it.wire == s } ?: Conservative
    }
}
