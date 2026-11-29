package com.ganguydhrubo.aira.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.ui.theme.AiraColors
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraSize
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.ui.theme.LocalSkinBackdrop
import com.ganguydhrubo.aira.ui.theme.SkinBackdrop
import com.ganguydhrubo.aira.ui.theme.rememberSkinBackdrop
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy

/**
 * Page background: a clean near-white (near-black in dark mode), no gradient.
 * When a background image is set it fills with the image and a scrim of the same colour on top (see [SkinBackdrop]); cards and text stay as they are.
 */
@Composable
fun PageBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val backdrop = rememberSkinBackdrop()
    // The structure is the same with or without an image: the image is read asynchronously, and changing the structure would rebuild the whole page inside and lose its state
    Box(
        modifier.fillMaxSize().background(AiraTheme.colors.bg).then(
            if (backdrop == null) Modifier else Modifier
                .onGloballyPositioned { backdrop.pageOrigin = it.positionInRoot(); backdrop.pageSize = it.size }
                .drawBehind { backdrop.draw(this, backdrop.pageOrigin) },
        ),
    ) {
        CompositionLocalProvider(LocalSkinBackdrop provides backdrop) { content() }
    }
}

/**
 * Page background colour: used where scrolling content must be covered, such as the fade under the top bar and the input bar.
 * When there is a background image and [color] is the page background colour, it draws a piece of the page background at the same position, joining up with the page background;
 * [fade] is a gradient from transparent to the page background colour, used as an alpha mask when there is a background image.
 */
fun Modifier.pageBackground(color: Color, fade: Brush? = null): Modifier = composed {
    val backdrop = LocalSkinBackdrop.current
    if (backdrop == null || color != AiraTheme.colors.bg) return@composed if (fade != null) background(fade) else background(color)
    var origin by remember { mutableStateOf(Offset.Zero) }
    val placed = onGloballyPositioned { origin = it.positionInRoot() }
    if (fade == null) {
        placed.drawBehind { backdrop.draw(this, origin) }
    } else {
        // Draw the background first, then clip by the gradient alpha: transparent at the top, solid at the bottom
        placed.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawBehind {
                backdrop.draw(this, origin)
                drawRect(fade, blendMode = BlendMode.DstIn)
            }
    }
}

/** Card base: white + 5% black outline + a very light shadow; only the outline in dark mode. */
fun Modifier.cardSurface(colors: AiraColors, shape: Shape = AiraShapes.Card): Modifier =
    (if (colors.cardShadow.alpha > 0f) {
        shadow(6.dp, shape, clip = false, ambientColor = colors.cardShadow.copy(alpha = 0.45f), spotColor = colors.cardShadow.copy(alpha = 0.16f))
    } else this)
        .background(colors.surface, shape)
        .border(0.5.dp, colors.edge, shape)

/** Shadow of floating elements (input bar, buttons floating over content). */
fun Modifier.floatShadow(colors: AiraColors, shape: Shape): Modifier =
    shadow(14.dp, shape, clip = false, ambientColor = colors.floatShadow.copy(alpha = 0.3f), spotColor = colors.floatShadow.copy(alpha = 0.35f))

/** A card with its content clipped inside the rounded corners (the press effect of rows does not leave the corners). */
@Composable
fun AiraCard(modifier: Modifier = Modifier, shape: Shape = if (LocalPlainList.current) PlainCardShape else AiraShapes.Card, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().cardSurface(AiraTheme.colors, shape).clip(shape), content = content)
}

/**
 * Group card: a group of [ListRow]s. It brings its own 12dp spacing below, which with the [GroupLabel] of the next group (8 above) makes 20 between groups.
 * The dividers between rows are drawn by the rows themselves, starting at the text.
 */
@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (!LocalPlainList.current) {
        AiraCard(modifier.padding(bottom = 12.dp), content = content)
        return
    }
    // Simple list: the notes of rows (note of [ListRow] / [RadioRow]) do not go in the row but move below the card as a footnote
    val notes = remember { CardNotes() }
    Column(modifier.padding(bottom = 12.dp)) {
        CompositionLocalProvider(LocalCardNotes provides notes) { AiraCard(content = content) }
        val text = notes.footnote()
        if (text != null) {
            Text(text, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
                style = AiraType.Hint, color = AiraTheme.colors.ink3)
        }
    }
}

/** Notes handed up by the rows in one card. */
class CardNotes {
    internal class Note(val title: String, val text: String, val selected: Boolean?)
    internal val items = androidx.compose.runtime.mutableStateMapOf<Any, Note>()
    /** Icon of each row (null when a row has no icon). */
    internal val icons = androidx.compose.runtime.mutableStateMapOf<Any, Any?>()

    /** If the same icon appears three or more times in one group, or some rows have icons and some do not, the whole group shows no icons: icons appear only when they help tell rows apart. */
    internal val hideIcons: Boolean
        get() {
            val all = icons.values.toList()
            if (all.size < 2) return false
            val shown = all.filterNotNull()
            return shown.isNotEmpty() && (shown.size < all.size || shown.groupingBy { it }.eachCount().values.any { it >= 3 })
        }

    /** A single-choice group says only the selected item; with just one it says it directly; with several it lists line by line as "Title: note". */
    internal fun footnote(): String? {
        val all = items.values.toList()
        if (all.isEmpty()) return null
        all.firstOrNull { it.selected == true }?.let { return it.text }
        if (all.any { it.selected != null }) return null
        if (all.size == 1) return all[0].text
        return all.joinToString("\n") { "${it.title}:${it.text}" }
    }
}

val LocalCardNotes = androidx.compose.runtime.staticCompositionLocalOf<CardNotes?> { null }

/** Hand this row note to the card it is in; returns false when not in a simple-list card, and then the row shows it itself. */
@Composable
internal fun rememberCardNote(title: String, note: String?, selected: Boolean? = null): Boolean {
    val sink = LocalCardNotes.current ?: return false
    if (note.isNullOrEmpty()) return true
    val key = remember { Any() }
    androidx.compose.runtime.DisposableEffect(sink, key) { onDispose { sink.items.remove(key) } }
    androidx.compose.runtime.SideEffect { sink.items[key] = CardNotes.Note(title, note, selected) }
    return true
}

/** Status card: a round icon at the left, title and note at the right. Used for the overall status at the top of a page. */
@Composable
fun StateCard(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    tone: TileTone = TileTone.Neutral,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = AiraTheme.colors
    AiraCard(modifier.padding(bottom = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val (bg, fg) = tone.colors(c)
            if (LocalPlainList.current) {
                // Simple list: no round base; normal status uses the body colour, and only items that need you get a colour
                val tint = if (tone == TileTone.Neutral || tone == TileTone.Ok) c.ink else fg
                Icon(icon, null, Modifier.size(22.dp), tint = tint)
            } else Box(Modifier.size(36.dp).background(bg, CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(20.dp), tint = fg)
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = AiraType.BodyStrong, color = c.ink)
                if (!subtitle.isNullOrEmpty()) Text(subtitle, style = AiraType.Caption, color = c.ink3)
            }
            trailing()
        }
    }
}

// ---------- Floating glass ----------

/** Can do background blur (RenderEffect exists from Android 12); when it cannot, the glass falls back to an opaque card base. */
val GlassBlurSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** The picture of the content behind the glass: content is drawn in with [glassSource], and [GlassBar] takes it, blurs it and lays it under itself. */
@Stable
class GlassBackdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

/** Null when blur is not supported, and [GlassBar] then uses an opaque base. */
@Composable
fun rememberGlassBackdrop(): GlassBackdrop? {
    if (!GlassBlurSupported) return null
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassBackdrop(layer) }
}

/** Record this content as the glass background. The glass itself cannot be inside this content. */
fun Modifier.glassSource(backdrop: GlassBackdrop?): Modifier =
    if (backdrop == null) this
    else onGloballyPositioned { backdrop.origin = it.positionInRoot() }
        .drawWithContent {
            backdrop.layer.record { this@drawWithContent.drawContent() }
            drawLayer(backdrop.layer)
        }

private val GlassBlur = BlurEffect(30f, 30f, TileMode.Clamp)

/**
 * Shell of the glass input bar: translucent base + background blur + floating shadow, at least 52 high.
 * When [backdrop] is null (blur not supported, or nothing behind) an opaque base is used.
 */
@Composable
fun GlassBar(
    modifier: Modifier = Modifier,
    backdrop: GlassBackdrop? = null,
    shape: Shape = AiraShapes.Composer,
    content: @Composable RowScope.() -> Unit,
) {
    val c = AiraTheme.colors
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier.floatShadow(c, shape).clip(shape)
            .then(if (backdrop != null) Modifier.onGloballyPositioned { origin = it.positionInRoot() } else Modifier),
    ) {
        if (backdrop != null) {
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer { renderEffect = GlassBlur; clip = true }
                    .drawBehind {
                        val d = backdrop.origin - origin
                        translate(d.x, d.y) { drawLayer(backdrop.layer) }
                    },
            )
        }
        Row(
            Modifier.fillMaxWidth().background(if (backdrop != null) c.glass else c.surface)
                .border(0.5.dp, c.glassEdge, shape)
                .heightIn(min = AiraSize.Composer).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

/**
 * A small piece of floating frosted glass: white 72% + background blur + thin outline + floating shadow, sized to its content (used by the top bar menu / title / new button).
 * When [backdrop] is null (blur not supported, or nothing behind) an opaque base is used.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    backdrop: GlassBackdrop? = null,
    shape: Shape = AiraShapes.Pill,
    content: @Composable BoxScope.() -> Unit,
) {
    val c = AiraTheme.colors
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier.floatShadow(c, shape).clip(shape)
            .then(if (backdrop != null) Modifier.onGloballyPositioned { origin = it.positionInRoot() } else Modifier),
    ) {
        if (backdrop != null) {
            Box(
                Modifier.matchParentSize().graphicsLayer { renderEffect = GlassBlur; clip = true }
                    .drawBehind {
                        val d = backdrop.origin - origin
                        translate(d.x, d.y) { drawLayer(backdrop.layer) }
                    },
            )
        }
        Box(
            Modifier.background(if (backdrop != null) c.glass else c.surface)
                .border(0.5.dp, c.glassEdge, shape),
            content = content,
        )
    }
}

/** Simple-list style is on: groups are large-radius pure white cards, icons have no block behind them, and status capsules are written as grey text. */
val LocalPlainList = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Corner radius of group cards in the simple list. */
val PlainCardShape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp)

/** List pages such as Settings and AI calls: switch to the colours and styles of the simple list. */
@Composable
fun PlainListTheme(content: @Composable () -> Unit) {
    val base = AiraTheme.colors
    val colors = androidx.compose.runtime.remember(base) { base.forPlainList() }
    androidx.compose.runtime.CompositionLocalProvider(
        com.ganguydhrubo.aira.ui.theme.LocalAiraColors provides colors,
        LocalPlainList provides true,
        content = content,
    )
}

/** Hand in this row icon and get back the icon the row should actually draw (null when its group decides to show no icons). */
@Composable
internal fun rememberCardIcon(icon: androidx.compose.ui.graphics.vector.ImageVector?): androidx.compose.ui.graphics.vector.ImageVector? {
    val sink = LocalCardNotes.current ?: return icon
    val key = remember { Any() }
    androidx.compose.runtime.DisposableEffect(sink, key) { onDispose { sink.icons.remove(key) } }
    androidx.compose.runtime.SideEffect { sink.icons[key] = icon }
    return if (sink.hideIcons) null else icon
}
