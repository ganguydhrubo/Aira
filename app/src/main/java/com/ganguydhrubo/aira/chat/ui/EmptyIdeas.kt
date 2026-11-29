package com.ganguydhrubo.aira.chat.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.graphics.drawable.toBitmap
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.uiLocale
import kotlin.random.Random
import com.ganguydhrubo.aira.settings.RecommendedTask
import com.ganguydhrubo.aira.ui.theme.AiraIcons

/**
 * An example in an empty conversation: tapping it fills the prompt of [task] into the input box; [app] is the icon of the matching app on the phone,
 * and when there is none it looks at [site] (the website own logo), and if there is none either it uses [fallback].
 */
internal data class Idea(val task: RecommendedTask, val app: ImageBitmap?, val fallback: ImageVector, val site: Int? = null, val blurb: String? = null)

/** Built-in inspiration examples: text + which kind of system action is used to find an app that can take it. Ones with no app found are not shown. */
private class Seed(val id: String, val text: Int, val intent: () -> Intent, val fallback: ImageVector)

private val seeds = listOf(
    Seed("maps", R.string.chat_idea_maps, { Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=coffee")) }, AiraIcons.Globe),
    Seed("camera", R.string.chat_idea_camera, { Intent(MediaStore.ACTION_IMAGE_CAPTURE) }, AiraIcons.Camera),
    Seed("sms", R.string.chat_idea_sms, { Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")) }, AiraIcons.Message),
    Seed("news", R.string.chat_idea_news, { Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")) }, AiraIcons.Search),
    Seed("dark", R.string.chat_idea_dark, { Intent(Settings.ACTION_SETTINGS) }, AiraIcons.Moon),
    Seed("music", R.string.chat_idea_music, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC) }, AiraIcons.Spark),
    Seed("email", R.string.chat_idea_email, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL) }, AiraIcons.Message),
    Seed("screenshot", R.string.chat_idea_screenshot, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY) }, AiraIcons.Photo),
    Seed("meeting", R.string.chat_idea_meeting, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR) }, AiraIcons.Calendar),
)

/** If the phone has fewer than this many entries from the example library installed, fill up with system action examples so the scrolling rows are not too empty. */
private const val MIN_LIBRARY = 8

/** Content of an empty conversation: a few promo examples rotating above, and two scrolling rows of examples below. */
internal data class EmptyIdeas(val featured: List<Idea>, val rows: List<List<Idea>>)

/**
 * The promo cards above are the few hard-coded in [ChatCopy.promos], by current UI language; the two scrolling rows below come from the [IdeaLibrary] example library,
 * listing only apps installed on the phone. When too few are installed, a few system actions (maps, camera, calendar, ...) fill up. Reads PackageManager, so call it on a background thread.
 */
internal fun loadEmptyIdeas(context: Context, random: Random): EmptyIdeas {
    val pm = context.packageManager
    fun iconOf(pkg: String): ImageBitmap? = icons.getOrPut(pkg) {
        runCatching { pm.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull() ?: return null
    }
    fun handler(intent: Intent): String? = runCatching {
        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }.firstOrNull { it != "android" && it != context.packageName }
    }.getOrNull()

    val featured = ChatCopy.promos.mapIndexed { i, p ->
        val (pkg, site) = when (p.kind) {
            ChatCopy.ExampleKind.Web -> null to R.drawable.ic_site_github
            // X is used for every language; when the app is not installed, X uses its own logo
            ChatCopy.ExampleKind.Follow -> "com.twitter.android" to R.drawable.ic_site_x
            ChatCopy.ExampleKind.Share -> context.packageName to null
            else -> null to null
        }
        Idea(RecommendedTask("promo-$i", p.title, p.prompt), pkg?.let(::iconOf), fallbackFor(p.kind), site, p.blurb)
    }
    val library = IdeaLibrary.load(context, uiLocale()).mapIndexedNotNull { i, e ->
        val icon = e.packages.firstNotNullOfOrNull(::iconOf) ?: return@mapIndexedNotNull null
        e.scene to Idea(RecommendedTask("idea-lib-$i", e.text, e.text), icon, AiraIcons.Spark)
    }
    val filler = if (library.size >= MIN_LIBRARY) emptyList() else seeds.mapNotNull { seed ->
        val pkg = handler(seed.intent()) ?: return@mapNotNull null
        val text = tr(seed.text)
        "system-${seed.id}" to Idea(RecommendedTask("idea-${seed.id}", text, text), iconOf(pkg), seed.fallback)
    }
    val rows = IdeaLibrary.arrange(library + filler, { it.first }, random).map { row -> row.map { it.second } }
    return EmptyIdeas(featured, rows)
}

/** App icons already drawn, by package name; after an app changes its icon it updates only after the process restarts, which is good enough. */
private val icons = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

private fun fallbackFor(kind: ChatCopy.ExampleKind): ImageVector = when (kind) {
    ChatCopy.ExampleKind.Web -> AiraIcons.Globe
    ChatCopy.ExampleKind.Follow -> AiraIcons.Person
    ChatCopy.ExampleKind.GroupChat -> AiraIcons.Message
    ChatCopy.ExampleKind.Share -> AiraIcons.Share
    ChatCopy.ExampleKind.Alarm -> AiraIcons.Alarm
    ChatCopy.ExampleKind.Schedule -> AiraIcons.Calendar
}
