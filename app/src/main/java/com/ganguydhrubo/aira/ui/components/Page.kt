package com.ganguydhrubo.aira.ui.components

import com.ganguydhrubo.aira.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraSpace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Skeleton of a sub-page: page background + top bar with back + a column of scrollable content (with [AiraSpace.Page] on the left and right, avoiding the navigation bar).
 * Put [GroupLabel] / [GroupCard] / [FooterNote] directly in the content.
 * When [scrollState] is not given, the one remembered in this page own composition is used, and it is lost as soon as the page leaves composition; for pages that are switched in one place and must return to their original position when flipped back,
 * the side that switches pages hands it in through [PageScrolls].
 */
@Composable
fun PageScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState? = null,
    viewportModifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = scrollState ?: rememberScrollState()
    // When re-entering composition with a carried position (coming back after a page switch), content that appears one frame late in the first-frame layout (the card footnotes of the simple list, see rememberCardNote) does not occupy space yet,
    // so the scrollable maximum is too small and the carried position would be cut short: wait until the maximum grows back and nobody has moved in the meantime, then put the original position back.
    // The carried position must be read in composition: the coroutine of a LaunchedEffect runs only after dispatch, by which time the first-frame layout may already have cut it short
    val wanted = remember(scroll) { scroll.value }
    val placed = remember(scroll) { CompletableDeferred<Unit>() }
    if (scrollState != null) LaunchedEffect(scroll) {
        placed.await()
        val clippedTo = scroll.value
        if (wanted > clippedTo && clippedTo == scroll.maxValue) {
            withTimeoutOrNull(CLIPPED_RESTORE_MS) { snapshotFlow { scroll.maxValue }.first { it >= wanted } }
            if (scroll.value == clippedTo && scroll.maxValue >= wanted) scroll.scrollTo(wanted)
        }
    }
    PageBackground(modifier) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title, AiraIcons.Back, onBack, stringResource(R.string.back))
            Column(
                Modifier.weight(1f).fillMaxWidth().then(viewportModifier)
                    .onPlaced { placed.complete(Unit) }
                    .verticalScroll(scroll)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = AiraSpace.Page),
            ) {
                Spacer(Modifier.height(AiraSpace.S4))
                content()
                Spacer(Modifier.height(AiraSpace.S24))
            }
        }
    }
}

/** After a carried position is cut short by the first frame, wait at most this long for the late content to appear; longer than that and the content is considered really shorter. */
private const val CLIPPED_RESTORE_MS = 500L

/**
 * Scroll positions remembered per page, for pages of a [PageScaffold] that are switched in one place: when switching to another page the current page leaves composition,
 * the position remembered by its own [rememberScrollState] is lost with it, and switching back returns to the top. The positions are kept at the level that switches pages
 * (always in composition while pages are flipped), and each page takes its own through [of] and hands it to the `scrollState` of [PageScaffold];
 * when the page is rebuilt (UI language changed, restored after the process was reclaimed) they are brought back through the [Saver]. Saved positions are recorded by enum name, so pages flipped in one place must be in the same enum.
 */
class PageScrolls(saved: Map<String, Any?> = emptyMap()) {
    /** The positions saved for each page before the rebuild; applied at the top the first time that page is fetched. */
    private val pending = saved.mapValues { (_, position) -> (position as? Number)?.toInt() ?: 0 }.toMutableMap()
    private val states = HashMap<Enum<*>, ScrollState>()

    /** The scroll state of [page], created the first time it is fetched. */
    fun of(page: Enum<*>): ScrollState = states.getOrPut(page) {
        ScrollState(0).also { it.dispatchRawDelta((pending.remove(page.name) ?: 0).toFloat()) }
    }

    companion object {
        val Saver: Saver<PageScrolls, Any> = mapSaver(
            save = { scrolls -> scrolls.states.mapKeys { (page, _) -> page.name }.mapValues { (_, state) -> state.value } },
            restore = { PageScrolls(it) },
        )
    }
}
