package com.ganguydhrubo.aira.core.safety.verify

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * One source of an answer: points back to an observation in the evidence ledger ([obsId], see [com.ganguydhrubo.aira.core.screen.observation.Observation.id]),
 * whatever it is (a screen, a page, a file, some command output, a reply).
 * [kind] is the kind of observation ([com.ganguydhrubo.aira.core.screen.observation.ObsKind.wire]; in old records it is screen / web / app_ai / output / fact);
 * [source] is the capability that gave it (old records have none); [place] is where it was read (app package name, "site domain" or web address, command or file), [title] is that page's own title;
 * [step] is the step it was read in; [mediaIds] are the screenshot ids saved at that step (empty if none).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AnswerSource(
    @JsonNames("entryId") val obsId: Int, val kind: String, val place: String?, val title: String?, val step: Int,
    val mediaIds: List<Int> = emptyList(), val source: String? = null,
)

/** The sources of an answer are found by code, not written by the model: the observations in the evidence ledger that the facts in the answer match. */
object AnswerSources {
    /** At most this many places are listed. */
    const val MAX = 6

    /**
     * [media] are the screenshot ids saved at each step (step -> ids). When the answer has facts that match, those observations are listed;
     * when the answer has no fact to match ("Bluetooth turned on"), the last observation is used, since that is where the result the answer speaks of is. Empty if nothing was read.
     */
    fun of(ledger: EvidenceLedger, goal: String, answer: String, media: Map<Int, List<Int>>): List<AnswerSource> {
        val hits = ledger.supporting(goal, answer).ifEmpty { listOfNotNull(ledger.all.lastOrNull()) }
        return hits.map { AnswerSource(it.id, it.kind.wire, it.where, it.title, it.step, media[it.step].orEmpty(), it.source) }
            .takeLast(MAX)
    }
}
