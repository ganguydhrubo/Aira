package com.ganguydhrubo.aira.chat.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.testTag
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.learn.knowledge.FrontMatter
import com.ganguydhrubo.aira.core.learn.skills.SkillStatus
import com.ganguydhrubo.aira.settings.RecommendedTask
import com.ganguydhrubo.aira.ui.components.ButtonKind
import com.ganguydhrubo.aira.ui.components.ButtonSize
import com.ganguydhrubo.aira.ui.components.DirectionalIcon
import com.ganguydhrubo.aira.ui.components.AiraButton
import com.ganguydhrubo.aira.ui.components.AiraCard
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.PlainListTheme
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.ganguydhrubo.aira.ui.Route

/** One item in the skill list: the UI uses the display name and description written in the head of SKILL.md. */
internal data class PlusSkill(val name: String, val display: String, val description: String)

/** The page being looked at in the "+" panel. */
private enum class PlusView { Main, Photos, Skills, Tasks }

/** The height the drag handle at the top of the dialog takes; it must be subtracted from the 82% of the whole screen. */
private val PlusHandleHeight = 22.dp
private val PlusInset = 12.dp

/** Text on the clipboard; null when there is none, or when there is only non-text content. */
internal fun readClipboardText(context: Context): String? {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

/**
 * The feature panel opened by "+": it rises from the bottom and first takes half the screen; drag (or scroll) up to 82%, and drag down, tap the scrim or press back to close.
 * In three layers: at the top a row of four buttons and recent photos, to put things into this message; in the middle two large cards (Teach Aira, Skills) that decide how this turn is done; at the bottom
 * a "Common" row that leads to common phrases, saved lists and flows. The album, skills and common items turn to second-level pages inside the panel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPlusSheet(
    selected: List<PendingAttachment>,
    onDismiss: () -> Unit,
    onPicked: (List<String>) -> Unit,
    onToggle: (PendingAttachment) -> Boolean,
    onFull: () -> Unit,
    onDeviceFiles: (() -> Unit)?,
    onPaste: () -> Unit,
    /** A demonstration can start only when empty; null while a task is running, and this row does not appear. */
    onTeach: (() -> Unit)?,
    onChecklists: () -> Unit,
    onWorkflows: () -> Unit,
    tasks: List<RecommendedTask>,
    onPickTask: (RecommendedTask) -> Unit,
    onPickSkill: (PlusSkill) -> Unit,
) {
    val context = LocalContext.current
    val attach = rememberAttachLaunchers(onPicked, onToggle, onFull, onDeviceFiles)
    var view by remember { mutableStateOf(PlusView.Main) }
    // Skills need disk reads; they are read only when the "Skills" page is really reached, so opening and closing the panel does no extra reading
    val skills by produceState<List<PlusSkill>?>(null, view) {
        if (view == PlusView.Skills && value == null) {
            value = withContext(Dispatchers.IO) { loadSkills(context) }
        }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    // The same simple-list colors as the settings page: white blocks on a light gray base, with no outline
    PlainListTheme {
    val c = AiraTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.bg,
        shape = AiraShapes.SheetTop,
        dragHandle = { PlusHandle() },
        scrimColor = Color.Black.copy(alpha = 0.28f),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // From half screen to 82% of the whole screen: the handle plus the content is exactly this tall
            val body = (maxHeight * 0.82f - PlusHandleHeight).coerceAtLeast(0.dp)
            Column(Modifier.fillMaxWidth().height(body)) {
                when (view) {
                    PlusView.Main -> Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = PlusInset, vertical = 4.dp),
                    ) {
                        // The first block: put things into this message. The four buttons and recent photos sit in the same white card
                        AiraCard {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp)) {
                                QuickButton(AiraIcons.PhotoCamera, AttachCopy.CAMERA, "plus-camera", attach.camera)
                                QuickButton(AiraIcons.Photo, AttachCopy.ALBUM, "plus-album") { view = PlusView.Photos }
                                QuickButton(AiraIcons.Paperclip, AttachCopy.FILES, "plus-files", attach.files)
                                QuickButton(AiraIcons.Copy, stringResource(R.string.plus_clipboard), "plus-clipboard", onPaste)
                            }
                            val recent = attach.recent.orEmpty()
                            if (attach.access != PhotoAccess.None && recent.isNotEmpty()) {
                                PlusRecentRow(recent, selected, attach.toggle, onMore = { view = PlusView.Photos })
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        // The second block: how this turn is done, and reuse of what was saved. The same list as the settings page
                        AiraCard {
                            var first = true
                            onTeach?.let { teach ->
                                PlusRow(AiraIcons.Hand, stringResource(R.string.teach_menu), stringResource(R.string.plus_sub_teach), first = true, onClick = teach, tag = "plus-teach")
                                first = false
                            }
                            PlusRow(AiraIcons.Book, stringResource(R.string.memory_skills), null, first = first, onClick = { view = PlusView.Skills }, tag = "plus-skills", trailing = { RowChevron() })
                            PlusRow(
                                AiraIcons.Star, stringResource(R.string.plus_reuse), null,
                                onClick = { view = PlusView.Tasks }, tag = "plus-reuse",
                                trailing = {
                                    Text(stringResource(R.string.plus_reuse_hint), style = AiraType.Caption, color = c.ink3)
                                    RowChevron()
                                },
                            )
                            attach.deviceFiles?.let { open ->
                                PlusRow(AiraIcons.Folder, stringResource(R.string.device_browser_title), null, onClick = open, trailing = { RowChevron() })
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    PlusView.Photos -> PlusPhotosPage(
                        access = attach.access,
                        recent = attach.recent,
                        selected = selected,
                        onToggle = attach.toggle,
                        onGrant = attach.grant,
                        onAlbum = attach.album,
                        onBack = { view = PlusView.Main },
                    )
                    PlusView.Skills -> PlusSkillsPage(
                        skills = skills,
                        onPick = onPickSkill,
                        onBack = { view = PlusView.Main },
                    )
                    PlusView.Tasks -> PlusReusePage(
                        tasks = tasks,
                        onPick = onPickTask,
                        onChecklists = onChecklists,
                        onWorkflows = onWorkflows,
                        onBack = { view = PlusView.Main },
                    )
                }
            }
        }
    }
}
}

/** The handle at the top: a short 36x5 line; the semantics of dragging and tapping are given by the Material dialog shell. */
@Composable
private fun PlusHandle() {
    Box(Modifier.fillMaxWidth().height(PlusHandleHeight), contentAlignment = Alignment.Center) {
        Box(Modifier.size(width = 36.dp, height = 5.dp).background(AiraTheme.colors.ink3.copy(alpha = 0.35f), CircleShape))
    }
}

/**
 * One row in the panel: an icon block, a title, a line of explanation, and on the right there may be an arrow or something else.
 * When [first] is the first row of a card the upper divider is not drawn; the divider starts from the text.
 */
@Composable
private fun PlusRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    first: Boolean = false,
    onClick: () -> Unit,
    tag: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = AiraTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .then(if (first) Modifier else Modifier.drawBehind {
                val x = 50.dp.toPx()
                drawLine(c.hair, Offset(x, 0f), Offset(size.width, 0f), strokeWidth = 0.5.dp.toPx())
            })
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 16.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = c.ink2)
        Column(Modifier.weight(1f)) {
            Text(title, style = AiraType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrEmpty()) {
                Text(subtitle, style = AiraType.Caption, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke(this)
    }
}

/** The row at the top of a second-level page: back, title, and a link on the right. */
@Composable
private fun SheetHead(title: String, onBack: () -> Unit, trailing: (@Composable RowScope.() -> Unit)? = null) {
    val c = AiraTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.size(32.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            DirectionalIcon(AiraIcons.Back, stringResource(R.string.back), Modifier.size(16.dp), tint = c.ink)
        }
        Text(title, Modifier.weight(1f), style = AiraType.Label, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.invoke(this)
    }
}

/** A small link inside a second-level page ("All photos", "Change access"). */
@Composable
private fun SheetLink(text: String, onClick: () -> Unit) {
    Text(
        text,
        Modifier.clip(AiraShapes.Tile).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp),
        style = AiraType.Hint, color = AiraTheme.colors.accent,
    )
}

/**
 * The recent photos in the first card: the newest four thumbnails, with a "More" tile at the end that leads to the "Recent photos" page.
 * A tap selects or deselects, and a long press shows the large picture (the selected state does not change); when [onPreview] is empty the built-in viewer page of the App is used.
 */
@Composable
internal fun PlusRecentRow(
    recent: List<PendingAttachment>,
    selected: List<PendingAttachment>,
    onToggle: (PendingAttachment) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    onPreview: ((PendingAttachment) -> Unit)? = null,
) {
    val preview = onPreview ?: rememberPhotoPreview()
    Row(
        modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        recent.take(4).forEach { p ->
            Box(Modifier.weight(1f)) {
                RecentCell(p, AttachTray.order(selected, p.uri), onClick = { onToggle(p) }, onPreview = { preview(p) })
            }
        }
        MorePhotosTile(onMore)
    }
}

/** The "More" at the end of the recent photos: a gray tile as big as a thumbnail, with an icon and a line of text. When the text does not fit it is shortened and does not wrap. */
@Composable
private fun RowScope.MorePhotosTile(onClick: () -> Unit) {
    val c = AiraTheme.colors
    Box(
        Modifier.weight(1f).aspectRatio(1f).clip(AiraShapes.Tile).background(c.fill)
            .clickable(role = Role.Button, onClick = onClick).testTag("plus-more-photos"),
        contentAlignment = Alignment.Center,
    ) {
        // The icon has weight but does not fill: Column measures the text first, and when the cell is short it is the icon that shrinks, so the text is not cropped
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(AiraIcons.Photos, null, Modifier.weight(1f, fill = false).size(22.dp), tint = c.ink2)
            Text(
                AttachCopy.MORE, Modifier.testTag("plus-more-photos-label"),
                style = AiraType.Caption, color = c.ink2, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The second-level page of the album: four columns of recent photos (a tap selects, with the number at the top right; tap again to deselect; a long press shows the large picture and the selected state does not change). [onGrant] is for when photo permission was not given. */
@Composable
internal fun PlusPhotosPage(
    access: PhotoAccess,
    recent: List<PendingAttachment>?,
    selected: List<PendingAttachment>,
    onToggle: (PendingAttachment) -> Unit,
    onGrant: () -> Unit,
    onAlbum: () -> Unit,
    onBack: () -> Unit,
) {
    val c = AiraTheme.colors
    val preview = rememberPhotoPreview()
    Column(Modifier.fillMaxSize().padding(horizontal = PlusInset)) {
        SheetHead(
            title = if (access == PhotoAccess.Partial) AttachCopy.RECENT_PARTIAL else AttachCopy.RECENT,
            onBack = onBack,
            trailing = {
                if (access == PhotoAccess.Partial) SheetLink(AttachCopy.CHANGE, onGrant)
                SheetLink(AttachCopy.ALL, onAlbum)
            },
        )
        when {
            access == PhotoAccess.None -> Column(
                Modifier.fillMaxSize().padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            ) {
                Text(AttachCopy.NEED_ACCESS, style = AiraType.Caption, color = c.ink2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                AiraButton(AttachCopy.GRANT, onGrant, kind = ButtonKind.Primary, size = ButtonSize.Medium)
                Text(AttachCopy.GRANT_HINT, style = AiraType.Hint, color = c.ink3, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            recent == null -> Box(Modifier.fillMaxSize())
            recent.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(AttachCopy.NO_PHOTOS, style = AiraType.Caption, color = c.ink3)
            }
            else -> LazyVerticalGrid(
                GridCells.Fixed(4),
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(top = 2.dp, bottom = 12.dp),
            ) {
                items(recent, key = { it.uri }) { p ->
                    RecentCell(p, AttachTray.order(selected, p.uri), onClick = { onToggle(p) }, onPreview = { preview(p) })
                }
            }
        }
    }
}

/** The second-level page of skills: tapping one writes "Use this skill" into the input box and returns to the chat page. */
@Composable
private fun PlusSkillsPage(skills: List<PlusSkill>?, onPick: (PlusSkill) -> Unit, onBack: () -> Unit) {
    val c = AiraTheme.colors
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = PlusInset)) {
        SheetHead(title = stringResource(R.string.memory_skills), onBack = onBack)
        when {
            skills == null -> Box(Modifier.fillMaxWidth())
            skills.isEmpty() -> Text(
                stringResource(R.string.plus_skills_empty),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
                style = AiraType.Caption, color = c.ink3,
            )
            else -> AiraCard {
                skills.forEachIndexed { i, skill ->
                    PlusRow(AiraIcons.Book, skill.display, skill.description, first = i == 0, onClick = { onPick(skill) })
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** The second-level page of "Common": at the top go to saved lists and flows, and below are common phrases (a tap fills one into the input box, without sending). */
@Composable
private fun PlusReusePage(
    tasks: List<RecommendedTask>,
    onPick: (RecommendedTask) -> Unit,
    onChecklists: () -> Unit,
    onWorkflows: () -> Unit,
    onBack: () -> Unit,
) {
    val c = AiraTheme.colors
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = PlusInset)) {
        SheetHead(title = stringResource(R.string.plus_reuse), onBack = onBack)
        AiraCard {
            PlusRow(AiraIcons.ListChecks, stringResource(R.string.checklists_title), null, first = true, onClick = onChecklists, trailing = { RowChevron() })
            PlusRow(AiraIcons.Route, stringResource(R.string.workflows_title), null, onClick = onWorkflows, trailing = { RowChevron() })
        }
        Spacer(Modifier.height(16.dp))
        PlusLabel(stringResource(R.string.plus_reuse_phrases))
        if (tasks.isEmpty()) {
            Text(
                stringResource(R.string.recommendations_empty),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                style = AiraType.Caption, color = c.ink3,
            )
        } else {
            AiraCard {
                tasks.forEachIndexed { i, task ->
                    PlusRow(AiraIcons.Star, task.title, task.prompt, first = i == 0, onClick = { onPick(task) })
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun PlusLabel(text: String) {
    Text(text, Modifier.padding(start = 16.dp, bottom = 6.dp), style = AiraType.Caption, color = AiraTheme.colors.ink3)
}

/** A button in the first row: the icon and a line of text below it, the whole block tappable. */
@Composable
private fun RowScope.QuickButton(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    val c = AiraTheme.colors
    Column(
        Modifier.weight(1f).clip(AiraShapes.Tile).clickable(role = Role.Button, onClick = onClick).padding(vertical = 10.dp).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(26.dp), tint = c.ink)
        Text(label, style = AiraType.Caption, color = c.ink2, maxLines = 1)
    }
}

/** Personal skills that have been accepted; disabled ones are not listed (it is no longer used), and the display name and description are taken from the head of SKILL.md. */
private fun loadSkills(context: Context): List<PlusSkill> {
    val files = (context.applicationContext as? AiraApp)?.memory?.skills() ?: return emptyList()
    return files.list()
        .filter { it.status != SkillStatus.suspended }
        .map { s ->
            val meta = FrontMatter.parse(s.markdown).first
            PlusSkill(
                name = s.name,
                display = (meta["display"] as? String)?.takeIf { it.isNotBlank() } ?: s.name,
                description = (meta["description"] as? String).orEmpty(),
            )
        }
}
