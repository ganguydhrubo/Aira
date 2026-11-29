package com.ganguydhrubo.aira.browser

import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * How a site looks on the browser page: its name ([name], null if it cannot be read) and where the name came from ([rank], see [SiteNames]),
 * and the time the site icon was saved ([iconAtMs], null when there is no icon; the UI uses it to decide whether to reread the icon file).
 */
data class SiteLook(val name: String?, val rank: Int, val iconAtMs: Long?)

/** Everything the UI needs to draw one site: the name, the first character of the name, the background colour (used when there is no icon), the icon file and its version. */
data class SiteFace(val host: String, val name: String, val initial: String, val color: Long, val icon: File?, val iconAtMs: Long)

/**
 * Names and icons of sites: recorded when the user opens a page in the browser page (the name comes from the page, the icon from the site icon the WebView receives), used by "Favorites" and "Recently opened".
 * Recorded by host name; also recorded on the registrable domain (when that has nothing better yet), so pages on other subdomains of the same site are recognised too.
 * Names are kept in a JSON file in the App's private directory, and icons are PNGs in the icons directory beside it; a broken file restarts from an empty table.
 */
class SiteLooks(dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val file = File(dir, FILE)
    private val iconDir = File(dir, ICONS)
    private val _entries = MutableStateFlow(load())

    /** Host name -> look. */
    val entries: StateFlow<Map<String, SiteLook>> = _entries.asStateFlow()

    /** Record the name the page gives: replaced only if its origin is no worse than the existing one. */
    @Synchronized
    fun named(host: String, name: String, rank: Int) {
        val n = name.trim().takeIf { it.isNotEmpty() } ?: return
        var map = _entries.value
        keys(host).forEachIndexed { i, h ->
            val cur = map[h]
            // The host name itself: an equally reliable new name also replaces; the registrable domain: replaced only when more reliable (pages on other subdomains must not take the home page's name)
            val replace = cur?.name == null || (if (i == 0) rank >= cur.rank else rank > cur.rank)
            if (replace && cur?.name != n) map = map + (h to SiteLook(n, rank, cur?.iconAtMs))
        }
        if (map != _entries.value) save(map)
    }

    /**
     * Ask here before writing an icon into [iconFile]: which host names to save it under. Saved when the host name itself has no icon or has one older than [ICON_REFRESH_MS];
     * also saved once on the registrable domain when that has no icon yet. An icon arrives with every page opened, so this avoids rewriting each time.
     */
    @Synchronized
    fun iconTargets(host: String): List<String> = keys(host).filterIndexed { i, h ->
        val at = _entries.value[h]?.iconAtMs
        at == null || (i == 0 && clock() - at >= ICON_REFRESH_MS)
    }

    /** The icon file of this host name (may not exist yet). */
    fun iconFile(host: String): File = File(iconDir, "${host.lowercase()}.png")

    /** The icon has been written into [iconFile]. */
    @Synchronized
    fun iconSaved(host: String) {
        val h = host.lowercase()
        val cur = _entries.value[h]
        save(_entries.value + (h to SiteLook(cur?.name, cur?.rank ?: 0, clock())))
    }

    /** The look needed to draw this site: first look for the host name itself, then the registrable domain; when neither exists, the name and background colour are derived from the host name. */
    fun face(host: String): SiteFace = faceOf(host, _entries.value, ::iconFile)

    @Synchronized
    fun clear() {
        iconDir.listFiles()?.forEach { it.delete() }
        save(emptyMap())
    }

    private fun load(): Map<String, SiteLook> {
        if (!file.isFile) return emptyMap()
        return try {
            (Json.parseToJsonElement(file.readText()) as? JsonObject)?.mapNotNull { (h, e) ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val rank = (o["rank"] as? JsonPrimitive)?.intOrNull ?: 0
                // A name that was made earlier from another page's title may be wrong (see SiteNames): drop it and wait for the home page or the declared site name to make a new one
                val name = (o["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { rank >= SiteNames.RANK_HOME_TITLE }
                h to SiteLook(name, if (name == null) 0 else rank, (o["iconAt"] as? JsonPrimitive)?.longOrNull)
            }?.toMap().orEmpty()
        } catch (e: SerializationException) {
            emptyMap()
        }
    }

    private fun save(map: Map<String, SiteLook>) {
        _entries.value = map
        file.parentFile?.mkdirs()
        val json = JsonObject(map.mapValues { (_, l) ->
            buildJsonObject {
                l.name?.let { put("name", it) }
                put("rank", l.rank)
                l.iconAtMs?.let { put("iconAt", it) }
            }
        }).toString()
        // Write a temporary file first and then rename, so being killed half-way does not leave half a file
        val tmp = File(file.parentFile, "$FILE.tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(file)) {
            file.writeText(json)
            tmp.delete()
        }
    }

    companion object {
        private const val FILE = "browser_sites.json"
        private const val ICONS = "browser_icons"
        /** The icon of the same host name is saved again only after this long (to keep up when a site changes its icon). */
        const val ICON_REFRESH_MS = 24L * 60 * 60 * 1000

        /** The host name itself, plus its registrable domain (when different). */
        fun keys(host: String): List<String> {
            val h = host.trim().lowercase().removePrefix("www.")
            if (h.isEmpty()) return emptyList()
            val site = WebUrlPolicy.registrable(h)
            return if (site == null || site == h) listOf(h) else listOf(h, site)
        }

        fun faceOf(host: String, looks: Map<String, SiteLook>, iconFile: (String) -> File?): SiteFace {
            val found = keys(host).mapNotNull { looks[it] }
            val name = found.firstNotNullOfOrNull { it.name } ?: SiteNames.fallback(host)
            val iconKey = keys(host).firstOrNull { looks[it]?.iconAtMs != null }
            return SiteFace(
                host, name, SiteNames.initial(name), SiteTiles.color(host),
                iconKey?.let(iconFile), iconKey?.let { looks[it]?.iconAtMs } ?: 0L,
            )
        }
    }
}

/**
 * Where a site's name comes from; the more reliable, the larger [rank]: the site name declared by the page (og:site_name, application-name) is the most reliable;
 * the title of the home page comes next (mostly it starts with the site name). Titles of other pages are not used to make a name: which part of them is the site name is uncertain, and the last part of the title of a sign-in or error page
 * is often a page name such as "Unified sign-in", which would rename the site wrongly. When there is none, one is derived from the host name.
 */
object SiteNames {
    const val RANK_DECLARED = 3
    /** A name of lower origin than this (recorded earlier from another page's title) is no longer used and is dropped when read in (see [SiteLooks]). */
    const val RANK_HOME_TITLE = 2
    /** When a name is too long it is cut to this many characters (a cell in the grid cannot hold more). */
    const val MAX_LEN = 12

    /** The separators often used between the site name and the page name in a title: a dash or colon with spaces on both sides, or a vertical bar, underscore or middle dot. */
    private val SEPARATORS = Regex("""\s+[-–—:]\s+|\s*[|_·•]\s*""")

    /** Pick a name and its origin from what was read on the page: the declared site name, or the first part of the home page title; null if none can be picked. */
    fun pick(declared: String?, title: String?, homePage: Boolean): Pair<String, Int>? {
        clean(declared)?.let { return it to RANK_DECLARED }
        if (!homePage) return null
        val first = title?.split(SEPARATORS)?.firstNotNullOfOrNull(::clean) ?: return null
        return first to RANK_HOME_TITLE
    }

    /** A read-only script that reads the site name and title in the page's main frame; the result is JSON of {site, title} (wrapped in one more string by evaluateJavascript). */
    val SCRIPT = """(function(){try{function m(s){var e=document.querySelector(s);return e&&e.content?String(e.content):'';}
return JSON.stringify({site:m('meta[property="og:site_name"]')||m('meta[name="application-name"]')||m('meta[name="apple-mobile-web-app-title"]'),title:String(document.title||'')});}catch(x){return null;}})()"""

    /** Parse the result of [SCRIPT]: (declared site name, title); null if it cannot be read. */
    fun parse(raw: String?): Pair<String?, String?>? {
        val inner = runCatching { (Json.parseToJsonElement(raw ?: return null) as? JsonPrimitive)?.takeIf { it.isString }?.content }.getOrNull() ?: return null
        val o = runCatching { Json.parseToJsonElement(inner) as? JsonObject }.getOrNull() ?: return null
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        return str("site") to str("title")
    }

    /** A path that is empty or / counts as the home page. */
    fun isHomePage(url: String): Boolean {
        val path = runCatching { java.net.URI(url.trim()).rawPath }.getOrNull().orEmpty()
        return path.isEmpty() || path == "/"
    }

    /** When no name was read: the registrable domain with the suffix removed (shop.example.com -> example); an IP and the like as is. */
    fun fallback(host: String): String {
        val h = host.trim().lowercase().removePrefix("www.")
        if ('.' !in h || h.startsWith("[") || h.all { it.isDigit() || it == '.' }) return h
        WebUrlPolicy.registrable(h)?.let { return it.substringBefore('.') }
        return h.substringBeforeLast('.')
    }

    /** The first character of the name (uppercased for Latin letters). */
    fun initial(name: String): String {
        val cp = name.trim().codePointAt0() ?: return "?"
        return String(Character.toChars(cp)).uppercase()
    }

    private fun String.codePointAt0(): Int? = if (isEmpty()) null else codePointAt(0)

    private fun clean(s: String?): String? {
        val t = s?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (t.length > MAX_LEN) t.take(MAX_LEN).trimEnd() else t
    }
}

/** The background colour of the site tile when there is no icon: fixed by host name (www not counted), so the same site is always the same. */
object SiteTiles {
    /** A few colours that hold down white text in both light and dark (ARGB). */
    val PALETTE = listOf(
        0xFFE5533D, 0xFFF08A24, 0xFFC9A100, 0xFF2E9E5B, 0xFF16A0A0,
        0xFF2F7DE1, 0xFF5B5BD6, 0xFF9A4FD0, 0xFFD6457F, 0xFF6B7280,
    )

    fun color(host: String): Long {
        val key = host.trim().lowercase().removePrefix("www.")
        // FNV-1a: even similar host names are told apart, and the result is the same every run
        var h = 0x811C9DC5.toInt()
        for (ch in key) h = (h xor ch.code) * 0x01000193
        return PALETTE[Math.floorMod(h, PALETTE.size)]
    }
}
