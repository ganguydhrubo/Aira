package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.agent.isSitePlace
import com.ganguydhrubo.aira.core.agent.siteHost

import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.record.RunStore
import java.io.File

data class SourceEntry(
    val step: Int,
    val place: String?,
    val title: String?,
    val text: String?,
    val screenshots: List<Int>,
)

data class SourceUi(val legacyText: String?, val entries: List<SourceEntry>)

/** Restores answer sources from the saved run record; an old record without Sources keeps the last set of screenshots. */
class SourceViewModel(
    private val store: RunStore,
    private val runId: String?,
    private val legacyText: String?,
    private val appLabel: (String) -> String = { it },
) {
    fun load(): SourceUi {
        val events = runId?.let(store::events).orEmpty()
        val observations = events.filterIsInstance<RunEvent.Observed>().associateBy { it.id }
        val sources = events.filterIsInstance<RunEvent.Sources>().lastOrNull()?.items.orEmpty()
        val entries = if (sources.isNotEmpty()) sources.map { source ->
            val observed = observations[source.obsId]
            SourceEntry(
                step = source.step,
                place = source.place?.let { evidencePlace(it, appLabel) },
                title = source.title ?: observed?.title,
                text = observed?.text?.takeIf(String::isNotBlank),
                screenshots = source.mediaIds.distinct(),
            )
        } else {
            val last = events.filterIsInstance<RunEvent.Media>().groupBy { it.step }.maxByOrNull { it.key }
            last?.let { (step, shots) ->
                listOf(SourceEntry(step, shots.lastOrNull { it.place != null }?.place?.let { evidencePlace(it, appLabel) },
                    null, null, shots.map { it.mediaId }.distinct()))
            }.orEmpty()
        }
        return SourceUi(legacyText, entries)
    }

    fun screen(id: Int): File? = runId?.let { store.screen(it, id) }
}

private fun evidencePlace(place: String, appLabel: (String) -> String): String = when {
    place.isSitePlace() -> place.siteHost()
    place.startsWith("http://") || place.startsWith("https://") -> runCatching { java.net.URI(place).host }.getOrNull() ?: place
    com.ganguydhrubo.aira.core.tool.PACKAGE_NAME_RE.matches(place) -> appLabel(place)
    else -> place
}
