package com.ganguydhrubo.aira.chat.ui

import android.content.Context
import org.json.JSONObject
import java.util.Locale
import kotlin.random.Random

/**
 * The example library for the two scrolling rows at the bottom of an empty conversation (`assets/chat/empty_ideas.json`). One set per UI language:
 * the "intl" set uses apps popular overseas, with text in that language.
 * Each entry is bound to the package name of a specific app and is shown only if installed on the phone; the icon is that app own icon.
 */
internal object IdeaLibrary {
    private const val ASSET_PATH = "chat/empty_ideas.json"

    /** One example: a scene (food, shopping, ...; used only to keep similar ones apart), the package names that can take it (the first installed one in order), and this sentence. */
    data class Entry(val scene: String, val packages: List<String>, val text: String)

    @Volatile private var cached: JSONObject? = null

    fun load(context: Context, locale: Locale): List<Entry> = runCatching {
        val root = cached ?: JSONObject(context.assets.open(ASSET_PATH).use { it.readBytes().toString(Charsets.UTF_8) }).also { cached = it }
        val (set, key) = setFor(locale)
        val list = root.getJSONArray(set)
        (0 until list.length()).mapNotNull { i ->
            val e = list.getJSONObject(i)
            val texts = e.getJSONObject("text")
            val text = texts.optString(key).ifEmpty { texts.optString("en") }
            val pkgs = e.getJSONArray("packages").let { a -> (0 until a.length()).map(a::getString) }
            text.takeIf { it.isNotEmpty() }?.let { Entry(e.getString("scene"), pkgs, it) }
        }
    }.getOrDefault(emptyList())

    /** UI language -> (which set, which text to take). The legacy code "in" for Indonesian is treated as "id". */
    internal fun setFor(locale: Locale): Pair<String, String> {
        val lang = locale.language.let { if (it == "in") "id" else it }
        return "intl" to lang
    }

    /**
     * Arranged into two rows: shuffled within each scene, then one taken from each scene in turn (similar ones are not adjacent),
     * then one goes to the first row and one to the second. [random] changes each time a conversation is opened, so the order always feels fresh.
     */
    internal fun <T> arrange(items: List<T>, scene: (T) -> String, random: Random): List<List<T>> {
        val groups = items.groupBy(scene).values.map { it.shuffled(random).toMutableList() }.shuffled(random)
        val woven = buildList {
            while (groups.any { it.isNotEmpty() }) groups.forEach { g -> if (g.isNotEmpty()) add(g.removeAt(0)) }
        }
        return listOf(woven.filterIndexed { i, _ -> i % 2 == 0 }, woven.filterIndexed { i, _ -> i % 2 == 1 }).filter { it.isNotEmpty() }
    }
}
