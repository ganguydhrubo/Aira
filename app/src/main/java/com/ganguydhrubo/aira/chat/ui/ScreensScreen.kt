package com.ganguydhrubo.aira.chat.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.capsule.previewFrames
import com.ganguydhrubo.aira.capsule.sameFrame
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.task.TaskCenterState
import com.ganguydhrubo.aira.ui.components.EmptyNote
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.PageScaffold
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.ui.theme.AiraRadius
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext

/**
 * A task listed on this page and its virtual screen: a [displayId] of -1 means no screen is built yet (queued, or a pure chat that has not opened any App).
 * [foreground] is the display name of the App at the very top of that screen; null when it has not been found yet, or phone control is not connected. When [web] is true the built-in browser is in use.
 * The screen number is used only for sorting and fetching the picture, and is not shown to the user.
 */
data class ScreenRow(
    val key: String,
    val conversationId: String,
    val goal: String,
    val displayId: Int,
    val state: TaskState,
    val foreground: String? = null,
    val web: Boolean = false,
    /** How many things this task has done so far; when it changes, the top App is looked up again. */
    val acted: Int = 0,
)

/** The order of the list: ones with a screen built come first (in build order), and ones with no screen yet go after (keeping their original order). */
fun orderedScreens(rows: List<ScreenRow>): List<ScreenRow> =
    rows.filter { it.displayId >= 0 }.sortedBy { it.displayId } + rows.filter { it.displayId < 0 }

/**
 * The "Background screens" page entered from beside "In progress" in the sidebar: one card per running task, saying what it is doing, which App it is using and its state, and it can be expanded to see the live picture.
 * Read-only -- stopping a task and going back to the conversation are still done on the chat page and in the capsule; tapping a card returns to the conversation the task belongs to.
 *
 * The data is taken from the own flows of each task (state, screen, picture, things done), not from the "displayed task" copy that the service exposes:
 * under parallel tasks the screens that are not being displayed are real all the same. The top App is looked up again only when the task has done one more thing, and is not polled.
 */
@Composable
fun ScreensScreen(taskState: TaskCenterState, onBack: () -> Unit, onOpenConversation: (String) -> Unit) {
    val context = LocalContext.current
    val runs by taskState.runs.collectAsState()
    var rows by remember { mutableStateOf<List<ScreenRow>>(emptyList()) }
    LaunchedEffect(runs) {
        val list = runs
        if (list.isEmpty()) {
            rows = emptyList()
            return@LaunchedEffect
        }
        // Each task state, screen, browser and things done have their own flow: combined, a change in any one of them triggers a re-sort
        combine(list.map { run ->
            combine(run.state, run.displayId, run.webOpen, run.activities) { s, id, web, acts ->
                ScreenRow(run.key, run.conversationId, run.goal, id, s, web = web, acted = acts.size)
            }
        }) { it.toList() }.collect { rows = it }
    }

    // Tasks with a screen and how many things they have done: only when any of them has done one more thing is the top App of each screen asked again
    val probe = remember(rows) { rows.filter { it.displayId >= 0 }.map { it.displayId to it.acted } }
    var foreground by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    LaunchedEffect(probe) { foreground = foregroundOf(context, probe.map { it.first }) }

    ScreensContent(
        rows = orderedScreens(rows).map { r -> r.copy(foreground = foreground[r.displayId]) },
        onBack = onBack,
        onOpenConversation = onOpenConversation,
        frames = { key -> runs.firstOrNull { it.key == key }?.frames },
    )
}

/**
 * The page without state, for easy testing: [rows] is already sorted and the top App is already filled in.
 * [frames] gives the picture of that screen by task number; only when given is it subscribed to on expanding.
 */
@Composable
fun ScreensContent(
    rows: List<ScreenRow>,
    onBack: () -> Unit,
    onOpenConversation: (String) -> Unit,
    frames: (String) -> StateFlow<Bitmap?>? = { null },
) {
    PageScaffold(ScreensCopy.TITLE, onBack) {
        if (rows.isEmpty()) {
            EmptyNote(ScreensCopy.EMPTY)
            return@PageScaffold
        }
        rows.forEach { row -> ScreenCard(row, frames(row.key), onOpenConversation) }
        FooterNote(ScreensCopy.NOTE)
    }
}

/** One task: what it is doing, which App it is using, its state; tapping the row goes back to its conversation, and tapping "Show the live screen" expands the live picture. */
@Composable
private fun ScreenCard(row: ScreenRow, frames: StateFlow<Bitmap?>?, onOpenConversation: (String) -> Unit) {
    val c = AiraTheme.colors
    var open by rememberSaveable(row.key) { mutableStateOf(false) }
    GroupCard(Modifier.padding(top = 8.dp)) {
        ListRow(
            AiraIcons.Screens, row.goal.oneLine(), ScreensCopy.place(row),
            first = true, onClick = { onOpenConversation(row.conversationId) },
        ) { RowValue(ScreensCopy.state(row.state)) }
        if (row.displayId >= 0 || row.web) {
            Text(
                if (open) ScreensCopy.HIDE_PREVIEW else ScreensCopy.PREVIEW,
                Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp)
                    .clickable { open = !open }.testTag("screens-preview-${row.key}"),
                style = AiraType.Caption, color = c.accent,
            )
            if (open && frames != null) LiveFrame(frames)
        }
    }
}

/**
 * The live picture of this screen: at most 5 per second, and if it is the same as the last one it is not swapped (see [previewFrames]). Not subscribed when collapsed.
 * Tap once to enlarge to the whole screen, where you can pinch to zoom and drag -- an interface with small text is hard to read in this small block.
 */
@Composable
private fun LiveFrame(source: StateFlow<Bitmap?>) {
    val frames = remember(source) { source.filterNotNull().previewFrames(same = ::sameFrame) }
    val frame by frames.collectAsState(initial = null)
    val bmp = frame ?: return
    var zoom by remember { mutableStateOf(false) }
    Image(
        bmp.asImageBitmap(), stringResource(R.string.screens_zoom),
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            .height(260.dp).clip(AiraShapes.Tile)
            .clickable { zoom = true }.testTag("screens-zoom"),
        contentScale = ContentScale.Fit,
    )
    if (zoom) FrameZoom(bmp) { zoom = false }
}

/** The enlarged screen: the whole screen, pinch to zoom (1 to 6 times), drag to see the corners; tap outside or press back to close. */
@Composable
private fun FrameZoom(frame: Bitmap, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(AiraTheme.colors.bg.copy(alpha = 0.96f)).clickable { onDismiss() }
                .testTag("screens-zoom-dialog"),
            contentAlignment = Alignment.Center,
        ) {
            ZoomableFrame(frame, null, Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp))
        }
    }
}

@Composable
internal fun ZoomableFrame(frame: Bitmap, description: String?, modifier: Modifier = Modifier) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 6f)
        offset = if (scale <= 1f) Offset.Zero else offset + panChange
    }
    Image(
        remember(frame) { frame.asImageBitmap() }, description,
        modifier.transformable(state)
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
        contentScale = ContentScale.Fit,
    )
}

/** Asks the built-in helper which App is at the top of each screen, and converts it into a display name. When the helper is not connected nothing is looked up (this only affects the foreground row). */
private suspend fun foregroundOf(context: Context, ids: List<Int>): Map<Int, String> {
    if (ids.isEmpty()) return emptyMap()
    val hub = runCatching { PhoneServices.of(context).hub }.getOrNull() ?: return emptyMap()
    return withContext(Dispatchers.IO) {
        ids.mapNotNull { id ->
            val pkg = runCatching {
                val shell = hub.shell.value ?: return@runCatching null
                val task = shell.topTaskId(id)
                if (task < 0) null else shell.packageOfTask(task)
            }.getOrNull()
            pkg?.let { id to ConfirmationNotifier.appLabel(context, it) }
        }.toMap()
    }
}

/** A goal takes only one line in the list: line breaks and consecutive whitespace are merged into one space. */
private fun String.oneLine(): String = replace(Regex("\\s+"), " ").trim()

/** All the text on the page: no screen numbers, pixels, density or other developer things, only what the task is doing, what it is using, and how far it has got. */
object ScreensCopy {
    val TITLE: String get() = tr(R.string.screens_title)
    val EMPTY: String get() = tr(R.string.screens_empty)
    val NOTE: String get() = tr(R.string.screens_note)
    val PREVIEW: String get() = tr(R.string.screens_preview)
    val HIDE_PREVIEW: String get() = tr(R.string.screens_hide_preview)

    /** The second line of the card: which App (or the browser) is in use; there is a line each for no App opened yet, or not visible for the moment. */
    fun place(row: ScreenRow): String = when {
        row.web -> tr(R.string.screens_using_browser)
        row.displayId < 0 -> tr(R.string.screens_no_app)
        row.foreground != null -> tr(R.string.screens_using_app, row.foreground)
        else -> tr(R.string.screens_app_unknown)
    }

    fun state(state: TaskState): String = when (state) {
        TaskState.Idle -> tr(R.string.screens_waiting)
        is TaskState.Running -> tr(R.string.task_running)
        // Ones only waiting on a condition (screen locked, helper reconnecting) do not count as needing you; only those that need you to do something on the phone count
        is TaskState.Held -> if (state.reason.needsYou) tr(R.string.screens_needs_you) else tr(R.string.screens_waiting)
        is TaskState.WaitingTakeover, is TaskState.WaitingInput, is TaskState.WaitingConfirmation -> tr(R.string.screens_needs_you)
        is TaskState.Succeeded -> tr(R.string.task_done)
        is TaskState.Failed -> tr(R.string.task_not_done)
        TaskState.Cancelled -> tr(R.string.task_stopped)
    }
}
