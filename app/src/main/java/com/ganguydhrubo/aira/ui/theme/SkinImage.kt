package com.ganguydhrubo.aira.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.SkinBlur
import com.ganguydhrubo.aira.settings.SkinSpec
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Background image: one picture the user picks from the gallery, stored in the private App directory `files/skin/background.webp`.
 * On import it is shrunk to the screen and re-encoded, and the EXIF of the original (shooting location, time and so on) is not brought in; the main color of the picture is also extracted (see [SkinAccent]).
 * How it is displayed (scrim, blur, position, whether the accent color follows the picture) is in [SkinSpec].
 */
object SkinImage {
    private const val DIR = "skin"
    private const val FILE = "background.webp"

    /** Blur works by first shrinking to something very small and then enlarging: the long side is shrunk to this many pixels. It also works on Android 11, with no separate calculation at display time. */
    private const val LIGHT_BLUR_SIDE = 120
    private const val STRONG_BLUR_SIDE = 48

    private fun file(context: Context) = File(File(context.filesDir, DIR), FILE)

    /** Reads the picture, shrinks it to no more than the long side of the screen, saves it, and on success switches to a new version so the UI changes on the spot. Returns false if it cannot be read, and the original is untouched. */
    suspend fun import(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val metrics = context.resources.displayMetrics
        val maxSide = max(metrics.widthPixels, metrics.heightPixels)
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val scale = minOf(1f, maxSide.toFloat() / max(w, h))
                decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (e: IOException) {
            return@withContext false
        } catch (e: RuntimeException) {
            return@withContext false
        }
        val hue = SkinAccent.hue(pixels(shrink(bitmap, 48)))
        val target = file(context)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "$FILE.tmp")
        val written = try {
            tmp.outputStream().use { bitmap.compress(lossyWebp(), 85, it) }
        } catch (e: IOException) {
            false
        } finally {
            bitmap.recycle()
        }
        if (!written || !tmp.renameTo(target)) {
            tmp.delete()
            return@withContext false
        }
        val flags = FeatureFlags.get(context)
        // A new picture starts from the center; the scrim, blur and whether to take the color from the picture keep the last choice
        flags.setSkin(flags.skin().copy(version = System.currentTimeMillis(), focus = 0f, hue = hue))
        true
    }

    /** Switches back to a plain color background and deletes the saved picture. */
    fun clear(context: Context) {
        val flags = FeatureFlags.get(context)
        flags.setSkin(flags.skin().copy(version = 0L, hue = null))
        file(context).delete()
        cached = null
    }

    /** Only one decoded picture is kept in the process (by version and blur level), shared by all pages. */
    @Volatile private var cached: Pair<Pair<Long, SkinBlur>, ImageBitmap>? = null

    fun cachedFor(version: Long, blur: SkinBlur): ImageBitmap? = cached?.takeIf { it.first == version to blur }?.second

    fun load(context: Context, version: Long, blur: SkinBlur): ImageBitmap? {
        if (version == 0L) return null
        cachedFor(version, blur)?.let { return it }
        val full = BitmapFactory.decodeFile(file(context).path) ?: return null
        val shown = when (blur) {
            SkinBlur.Off -> full
            SkinBlur.Light -> shrink(full, LIGHT_BLUR_SIDE).also { full.recycle() }
            SkinBlur.Strong -> shrink(full, STRONG_BLUR_SIDE).also { full.recycle() }
        }
        return shown.asImageBitmap().also { cached = (version to blur) to it }
    }

    /** Shrinks by half each time until the long side is no more than [side], which is smoother than shrinking in one step, and enlarging it back gives a soft blur. */
    private fun shrink(src: Bitmap, side: Int): Bitmap {
        var b = src
        while (max(b.width, b.height) > side) {
            val f = max(0.5f, side.toFloat() / max(b.width, b.height))
            val next = Bitmap.createScaledBitmap(b, (b.width * f).roundToInt().coerceAtLeast(1), (b.height * f).roundToInt().coerceAtLeast(1), true)
            if (b !== src) b.recycle()
            b = next
        }
        return if (b === src) src.copy(Bitmap.Config.ARGB_8888, false) else b
    }

    private fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also {
        b.getPixels(it, 0, b.width, 0, 0, b.width, b.height)
        b.recycle()
    }
}

/**
 * The page background (picture + scrim). The page base ([com.ganguydhrubo.aira.ui.components.PageBackground]) draws it;
 * places that must block scrolling content, such as the fade under the top bar and the input bar, draw it again at the same position, so it looks joined to the page base as one piece.
 */
@Stable
class SkinBackdrop(image: ImageBitmap) {
    // When dragging the slider only these values are swapped and the object is not rebuilt: the measured page position is kept, so the picture does not flicker
    var image by mutableStateOf(image)
    var focus by mutableStateOf(0f)
    var scrim by mutableStateOf(Color.Transparent)

    /** The position and size of the page base in the window, measured by the page base. */
    var pageOrigin by mutableStateOf(Offset.Zero)
    var pageSize by mutableStateOf(IntSize.Zero)

    /** Draws the part of the page background that corresponds to this block in [scope]; [origin] is the position of this block in the window. */
    fun draw(scope: DrawScope, origin: Offset) = with(scope) {
        val pw = pageSize.width.toFloat()
        val ph = pageSize.height.toFloat()
        clipRect {
            if (pw > 0f && ph > 0f) {
                // The same position as when the picture fills the page (the extra part is cropped), centered left and right, and up and down by focus
                val scale = max(pw / image.width, ph / image.height)
                val dw = image.width * scale
                val dh = image.height * scale
                val left = (pw - dw) / 2f - (origin.x - pageOrigin.x)
                val top = (ph - dh) * (focus + 1f) / 2f - (origin.y - pageOrigin.y)
                drawImage(
                    image, IntOffset.Zero, IntSize(image.width, image.height),
                    IntOffset(left.roundToInt(), top.roundToInt()), IntSize(dw.roundToInt(), dh.roundToInt()),
                    filterQuality = FilterQuality.High,
                )
            }
            drawRect(scrim)
        }
    }
}

/** When there is a background picture under the page, it is that picture; the top bar and the fade use it to decide whether to draw a plain color or the background. */
val LocalSkinBackdrop = staticCompositionLocalOf<SkinBackdrop?> { null }

/** How the background picture in settings is displayed. A change takes effect on the spot without rebuilding the UI. */
@Composable
fun appearanceSkin(): SkinSpec {
    val context = LocalContext.current
    val flags = remember(context) { FeatureFlags.get(context) }
    val spec by remember(flags) { flags.skinChanges() }.collectAsState(flags.skin())
    return spec
}

/** The current page background; null when no background picture is set (or the picture cannot be read). */
@Composable
fun rememberSkinBackdrop(): SkinBackdrop? {
    val context = LocalContext.current
    val spec = appearanceSkin()
    val image by produceState(SkinImage.cachedFor(spec.version, spec.blur), spec.version, spec.blur) {
        value = withContext(Dispatchers.IO) { SkinImage.load(context, spec.version, spec.blur) }
    }
    val bg = AiraTheme.colors.bg
    val img = image ?: return null
    val backdrop = remember { SkinBackdrop(img) }
    // These values are read only when drawing, and swapped in directly during composition
    backdrop.image = img
    backdrop.focus = spec.focus
    backdrop.scrim = bg.copy(alpha = spec.scrim / 100f)
    return backdrop
}

// WEBP_LOSSY exists only from Android 11; on earlier systems the old WEBP is lossy compression when the quality is below 100
private fun lossyWebp(): Bitmap.CompressFormat =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
    else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
