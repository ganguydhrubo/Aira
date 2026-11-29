package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.agent.isSitePlace
import com.ganguydhrubo.aira.core.agent.siteHost

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.trPlural
import com.ganguydhrubo.aira.core.run.record.RunEvent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * The answer and evidence text on a result card are taken only from here. New answers carry no evidence section (the source is found by code from the evidence ledger, see [evidenceSource]);
 * for old run records and conversation files, the "Evidence:" section the model wrote itself at the end is still split out as before. If [evidence] is given it is used directly.
 */
fun answerParts(answer: String, evidence: String? = null): Pair<String, String?> =
    evidence?.trim()?.takeIf { it.isNotEmpty() }?.let { answer.trim() to it } ?: splitEvidence(answer)

/**
 * The source of an answer: the App or site it was in ([place], null when not known), the related screen numbers, and a note for each item ([items], "Step 3 · 12306 · Train lookup").
 * Taken from the run record: if the code recorded a source (a sources event) it is used; for old records, the last step that saved a screen is used.
 */
data class EvidenceSource(val place: String?, val screenshots: List<Int>, val items: List<String> = emptyList())

/** See [EvidenceSource]; [appLabel] turns a package name into an App name, and sites and URLs show the domain. */
fun evidenceSource(events: List<RunEvent>, appLabel: (String) -> String = { it }): EvidenceSource {
    events.filterIsInstance<RunEvent.Sources>().lastOrNull()?.items?.takeIf { it.isNotEmpty() }?.let { list ->
        fun where(p: String?) = p?.let { placeLabel(it, appLabel) }
        val items = list.map { s -> listOfNotNull(tr(R.string.step_number, s.step), where(s.place), s.title).joinToString(" · ") }
        return EvidenceSource(list.asReversed().firstNotNullOfOrNull { where(it.place) }, list.flatMap { it.mediaIds }.distinct(), items)
    }
    val shots = events.filterIsInstance<RunEvent.Media>()
    val lastStep = shots.maxOfOrNull { it.step } ?: return EvidenceSource(null, emptyList())
    val final = shots.filter { it.step == lastStep }
    val place = shots.lastOrNull { it.place != null }?.place?.let { if (it.isSitePlace()) it.siteHost() else appLabel(it) }
    return EvidenceSource(place, final.map { it.mediaId }.distinct())
}

/** The "place" of a web screen in the run record is written as "Site <domain>". */
internal const val SITE_PREFIX = "Site "

/** A place in a source: "Site domain" and a URL show the domain, a package name becomes the App name, and anything else (a command, a file) stays as it is. */
private fun placeLabel(place: String, appLabel: (String) -> String): String = when {
    place.isSitePlace() -> place.siteHost()
    place.startsWith("http://") || place.startsWith("https://") -> runCatching { java.net.URI(place).host }.getOrNull() ?: place
    com.ganguydhrubo.aira.core.tool.PACKAGE_NAME_RE.matches(place) -> appLabel(place)
    else -> place
}

/** The "Source" line: "Source · 12306 · 2 screenshots"; the part is left out when there is no place and no screenshot. */
fun sourceLabel(source: EvidenceSource?): String = listOfNotNull(
    tr(R.string.source_label), source?.place, source?.screenshots?.size?.takeIf { it > 0 }?.let { trPlural(R.plurals.screenshots, it) },
).joinToString(" · ")

/**
 * Splits an answer into "conclusion" and "evidence". In old run records and conversation files, the last line of the answer starts with "Evidence:";
 * the model does not always follow that, so "Basis / Source" and the case where it is written on after the end of a sentence are also recognized, and everything after counts as evidence.
 * When it cannot be recognized the whole thing is the conclusion, and no "Source" is put under the answer.
 */
fun splitEvidence(answer: String): Pair<String, String?> {
    val m = EVIDENCE.find(answer) ?: return answer.trim() to null
    val evidence = answer.substring(m.range.last + 1).trim()
    val main = answer.substring(0, m.range.first + m.groupValues[1].length).trim()
    if (evidence.isEmpty() || main.isEmpty()) return answer.trim() to null
    return main to evidence
}

// After the start of a paragraph or after end-of-sentence punctuation, it may carry a markdown prefix such as **, # or -
private val EVIDENCE = Regex("""(?i)(^|\n|[.!?]\s*)[\s*#>\-]*\**(?:evidence|basis|source)\**\s*:\**""")
