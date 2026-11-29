package com.ganguydhrubo.aira.browser.ui

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.ganguydhrubo.aira.ui.components.AiraTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ganguydhrubo.aira.browser.AddressInput
import com.ganguydhrubo.aira.browser.SearchEngine
import com.ganguydhrubo.aira.browser.SearchEngineSpec
import com.ganguydhrubo.aira.browser.BrowserPage
import com.ganguydhrubo.aira.browser.PageBookmark
import com.ganguydhrubo.aira.browser.SiteFace
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import com.ganguydhrubo.aira.ui.components.BarIconButton
import com.ganguydhrubo.aira.ui.components.ButtonSize
import com.ganguydhrubo.aira.ui.components.Hairline
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.AiraButton
import com.ganguydhrubo.aira.ui.components.AiraDialog
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraSize
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.ui.theme.AiraRadius
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.ganguydhrubo.aira.settings.ui.models.refresh

val BROWSER_DESKTOP_TAG: String get() = tr(R.string.browser_desktop)
val BROWSER_LOGIN_DONE: String get() = tr(R.string.browser_login_done)

internal val MiniShape = AiraShapes.Tile
internal val InitialSmall = AiraType.Caption.copy(fontWeight = FontWeight.Bold)

/**
 * The site tile: if there is a saved site icon it is drawn on a white background; if not, it is a background colour fixed by host name plus the first character of the name.
 * The icon file is read in the background, and what has been read stays in a small in-process cache (by file and save time).
 */
@Composable
fun SiteTile(face: SiteFace, size: Dp, shape: Shape, initialStyle: TextStyle) {
    val c = AiraTheme.colors
    val icon = rememberSiteIcon(face)
    if (icon != null) {
        Box(Modifier.size(size).background(Color.White, shape).border(0.5.dp, c.edge, shape).clip(shape), contentAlignment = Alignment.Center) {
            Image(icon, null, Modifier.size(size * 0.62f))
        }
    } else {
        Box(Modifier.size(size).background(Color(face.color), shape), contentAlignment = Alignment.Center) {
            Text(face.initial, style = initialStyle, color = Color.White, maxLines = 1)
        }
    }
}

private object SiteIcons {
    val cache = LruCache<String, ImageBitmap>(64)
}

@Composable
private fun rememberSiteIcon(face: SiteFace): ImageBitmap? {
    val file = face.icon
    val key = file?.let { "${it.path}@${face.iconAtMs}" }
    val icon by produceState(key?.let { SiteIcons.cache.get(it) }, key) {
        if (file == null || key == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }.getOrNull() }
            ?.also { SiteIcons.cache.put(key, it) }
    }
    return icon
}

/**
 * The web page's top bar: close (back to the start page), the address bar, refresh (stop while loading), and below it a 2dp progress bar.
 * The address bar normally shows only the lock and the site name (the searched words on a search results page), with a small "Desktop" label in the desktop version; tapping expands it to the full URL, which can be edited, and "Cancel" on the right folds it back.
 */
@Composable
fun BrowserPageBar(
    page: BrowserPage,
    face: SiteFace?,
    onClose: () -> Unit,
    onSubmit: (String) -> Unit,
    onReload: () -> Unit,
    onStop: () -> Unit,
    engines: List<SearchEngineSpec> = SearchEngine.entries,
) {
    val c = AiraTheme.colors
    val focus = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(c.bg).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(
            Modifier.fillMaxWidth().height(AiraSize.TopBar).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (editing) {
                AddressEditor(page.url, Modifier.weight(1f).padding(start = 8.dp)) { input ->
                    editing = false
                    focus.clearFocus()
                    onSubmit(input)
                }
                Text(
                    tr(R.string.cancel), Modifier.clip(AiraShapes.Pill).clickable(role = Role.Button) { editing = false; focus.clearFocus() }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    style = AiraType.Body, color = c.accent,
                )
            } else {
                BarIconButton(AiraIcons.Close, tr(R.string.browser_close_page), onClose)
                AddressPill(page, face, engines, Modifier.weight(1f)) { editing = true }
                if (page.loading) BarIconButton(AiraIcons.Stop, tr(R.string.chat_stop), onStop)
                else BarIconButton(AiraIcons.Refresh, tr(R.string.refresh), onReload)
            }
        }
        val progress = page.takeIf { it.loading }?.progress
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (progress != null) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(5, 100) / 100f).background(c.accent).testTag("browser-progress"))
            }
        }
    }
}

@Composable
private fun AddressPill(page: BrowserPage, face: SiteFace?, engines: List<SearchEngineSpec>, modifier: Modifier, onClick: () -> Unit) {
    val c = AiraTheme.colors
    val query = AddressInput.searchQuery(page.url, engines)
    val shown = query ?: face?.name ?: page.url
    Row(
        modifier.height(40.dp).clip(AiraShapes.Pill).background(c.fill)
            .clickable(onClickLabel = tr(R.string.browser_edit_url), role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp).testTag("browser-address-pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        when {
            query != null -> Icon(AiraIcons.Search, null, Modifier.size(14.dp), tint = c.ink3)
            page.url.startsWith("https://") -> Icon(AiraIcons.Lock, tr(R.string.browser_secure), Modifier.size(14.dp), tint = c.ink3)
        }
        Text(shown, Modifier.weight(1f, fill = false), style = AiraType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (page.desktop) {
            Text(
                BROWSER_DESKTOP_TAG, Modifier.background(c.warnSoft, RoundedCornerShape(AiraRadius.BubbleTail)).padding(horizontal = 6.dp, vertical = 1.dp),
                style = TagText, color = c.warn, maxLines = 1,
            )
        }
    }
}

private val TagText = AiraType.Micro.copy(fontWeight = FontWeight.SemiBold)

/** The expanded address bar: the full URL is all selected, and on the keyboard it is "Go". */
@Composable
private fun AddressEditor(url: String, modifier: Modifier, onGo: (String) -> Unit) {
    val c = AiraTheme.colors
    val focus = remember { FocusRequester() }
    var text by remember { mutableStateOf(TextFieldValue(url, TextRange(0, url.length))) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(
        modifier.height(40.dp).background(c.surface, AiraShapes.Pill).border(1.5.dp, c.accent, AiraShapes.Pill).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(AiraIcons.Lock, null, Modifier.size(14.dp), tint = c.ink3)
        BasicTextField(
            text, { text = it },
            Modifier.weight(1f).focusRequester(focus).testTag("browser-address"),
            singleLine = true,
            textStyle = AiraType.Body.copy(color = c.ink, textDirection = androidx.compose.ui.text.style.TextDirection.Content),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { onGo(text.text) }),
        )
    }
}

/** The toolbar under the web page: back, forward, start page, share, more. */
@Composable
fun BrowserToolbar(
    page: BrowserPage,
    onBackPage: () -> Unit,
    onForward: () -> Unit,
    onHome: () -> Unit,
    onShare: () -> Unit,
    onMore: () -> Unit,
) {
    val c = AiraTheme.colors
    Column(Modifier.fillMaxWidth().background(c.bg).windowInsetsPadding(WindowInsets.navigationBars)) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.hair))
        Row(
            Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarIconButton(AiraIcons.Back, tr(R.string.back), onBackPage, enabled = page.canBack)
            BarIconButton(AiraIcons.Forward, tr(R.string.browser_forward), onForward, enabled = page.canForward)
            BarIconButton(AiraIcons.Home, tr(R.string.browser_home), onHome)
            BarIconButton(AiraIcons.Share, tr(R.string.share), onShare)
            BarIconButton(AiraIcons.More, tr(R.string.more), onMore)
        }
    }
}

/** The "Sign in for Aira" banner: says that this time the version Aira uses when working is in use, and tap "Signed in" after signing in. */
@Composable
fun LoginBanner(desktop: Boolean, onDone: () -> Unit) {
    val c = AiraTheme.colors
    val text = buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(tr(R.string.browser_login_for_aira)) }
        append(tr(R.string.browser_login_for_aira_sub, if (desktop) tr(R.string.browser_desktop) else tr(R.string.browser_mobile)))
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
            .background(c.accentSoft, AiraShapes.Button).padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("browser-login-banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(text, Modifier.weight(1f), style = AiraType.Caption, color = c.ink)
        AiraButton(BROWSER_LOGIN_DONE, onDone, size = ButtonSize.Small)
    }
}

/**
 * The "More" sheet: at the top is this site (icon, name, host name), and below are refresh, copy link, open in another browser, add to favorites (remove from favorites when already in it),
 * switch to desktop version / switch back to mobile version (this site does the same next time). Tapping any item closes the sheet first and then acts.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserMoreSheet(
    face: SiteFace?,
    host: String?,
    favorite: Boolean,
    desktop: Boolean,
    onDismiss: () -> Unit,
    onReload: () -> Unit,
    onCopy: () -> Unit,
    onOpenOutside: () -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleDesktop: () -> Unit,
    bookmarked: Boolean = false,
    onToggleBookmark: () -> Unit = {},
    onDownloads: () -> Unit = {},
    onTabs: () -> Unit = {},
    tabsCount: Int = 0,
    onHistory: () -> Unit = {},
    onFind: () -> Unit = {},
    onClearData: () -> Unit = {},
) {
    val c = AiraTheme.colors
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.surface, shape = AiraShapes.SheetTop) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp).testTag("browser-more")) {
            if (face != null && host != null) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SiteTile(face, 28.dp, MiniShape, InitialSmall)
                    Column(Modifier.weight(1f)) {
                        Text(face.name, style = AiraType.BodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(host, style = AiraType.Caption, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            fun act(f: () -> Unit): () -> Unit = { onDismiss(); f() }
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                ListRow(AiraIcons.Refresh, tr(R.string.refresh), first = true, onClick = act(onReload))
                ListRow(AiraIcons.Search, tr(R.string.browser_find), onClick = act(onFind))
                ListRow(AiraIcons.Copy, tr(R.string.browser_copy_link), onClick = act(onCopy))
                ListRow(AiraIcons.External, tr(R.string.browser_open_outside), onClick = act(onOpenOutside))
                ListRow(
                    AiraIcons.Bookmark,
                    if (bookmarked) tr(R.string.browser_bookmark_remove) else tr(R.string.browser_bookmark_add),
                    onClick = act(onToggleBookmark),
                )
                ListRow(AiraIcons.Download, tr(R.string.browser_downloads), onClick = act(onDownloads))
                ListRow(
                    AiraIcons.Apps, tr(R.string.browser_tabs), detail = tabsCount.takeIf { it > 0 }?.toString(),
                    onClick = act(onTabs),
                )
                ListRow(AiraIcons.Clock, tr(R.string.browser_history), onClick = act(onHistory))
                if (host != null) {
                    ListRow(AiraIcons.Star, if (favorite) tr(R.string.browser_unfavorite) else tr(R.string.browser_favorite), onClick = act(onToggleFavorite))
                    ListRow(
                        if (desktop) AiraIcons.Phone else AiraIcons.Desktop,
                        if (desktop) tr(R.string.browser_to_mobile) else tr(R.string.browser_to_desktop),
                        subtitle = if (desktop) tr(R.string.browser_keep_mobile) else tr(R.string.browser_keep_desktop),
                        onClick = act(onToggleDesktop),
                    )
                }
                ListRow(AiraIcons.Trash, tr(R.string.browser_clear_data), onClick = act(onClearData))
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/**
 * The bookmarks sheet: all bookmarks, newest first; "Edit" enters edit mode, tap a row to change its title, × removes, and "Done" exits.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksSheet(
    bookmarks: List<PageBookmark>,
    face: (String) -> SiteFace,
    onDismiss: () -> Unit,
    onOpen: (PageBookmark) -> Unit,
    onRemove: (PageBookmark) -> Unit,
    onRename: (PageBookmark, String) -> Unit,
) {
    val c = AiraTheme.colors
    var editing by rememberSaveable { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<PageBookmark?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        shape = AiraShapes.SheetTop,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp).testTag("browser-bookmarks")) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tr(R.string.browser_bookmarks), Modifier.weight(1f), style = AiraType.Title, color = c.ink)
                if (bookmarks.isNotEmpty()) {
                    Text(
                        if (editing) tr(R.string.done) else tr(R.string.browser_edit),
                        Modifier.clip(AiraShapes.Pill).clickable(role = Role.Button) { editing = !editing }.padding(horizontal = 10.dp, vertical = 8.dp),
                        style = AiraType.BodyStrong, color = c.accent,
                    )
                }
            }
            if (bookmarks.isEmpty()) {
                Text(
                    tr(R.string.browser_bookmark_empty), Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                    style = AiraType.Body, color = c.ink3,
                )
            }
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                bookmarks.forEachIndexed { i, b ->
                    if (i > 0) Hairline(start = 56.dp)
                    val host = WebUrlPolicy.host(b.url)
                    val site = host?.let { face(it).name } ?: b.url
                    SmallRow(
                        b.title.ifBlank { site }, host ?: b.url,
                        onClick = { if (editing) renaming = b else onOpen(b) },
                        lead = {
                            if (host != null) SiteTile(face(host), 28.dp, MiniShape, InitialSmall)
                            else Box(Modifier.size(28.dp).background(c.neutralSoft, MiniShape), contentAlignment = Alignment.Center) {
                                Icon(AiraIcons.Bookmark, null, Modifier.size(15.dp), tint = c.ink3)
                            }
                        },
                        trailing = {
                            if (editing) {
                                val remove = tr(R.string.browser_remove_site, b.title.ifBlank { site })
                                Box(
                                    Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = remove) { onRemove(b) },
                                    contentAlignment = Alignment.Center,
                                ) { Icon(AiraIcons.Close, remove, Modifier.size(16.dp), tint = c.ink3) }
                            }
                        },
                    )
                }
            }
        }
    }
    renaming?.let { b ->
        RenameBookmarkDialog(
            bookmark = b,
            onSave = { title -> onRename(b, title); renaming = null },
            onDismiss = { renaming = null },
        )
    }
}

/** Change a bookmark's title: the current title is prefilled, and an empty title is not saved. */
@Composable
private fun RenameBookmarkDialog(bookmark: PageBookmark, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var title by rememberSaveable(bookmark.url) { mutableStateOf(bookmark.title) }
    AiraDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.browser_bookmark_rename)) },
        text = {
            AiraTextField(title, { title = it }, singleLine = true, placeholder = { Text(tr(R.string.browser_bookmark_name)) })
        },
        confirmButton = {
            TextButton(onClick = { title.trim().takeIf { it.isNotEmpty() }?.let(onSave) }) { Text(tr(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) } },
    )
}
