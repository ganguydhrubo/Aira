package com.ganguydhrubo.aira.browser

import com.ganguydhrubo.aira.cap.web.SiteEntry
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** One cell of "Favorites": the host name to go to when opened, and whether it is signed in within Aira (it counts if any host name of this site is signed in). */
data class FavoriteSite(val host: String, val loggedIn: Boolean)

/** The user's changes to "Favorites": those they added themselves ([pinned], in the order added) and those they removed from it ([hidden]). */
data class FavoriteEdits(val pinned: List<String> = emptyList(), val hidden: Set<String> = emptySet())

/**
 * The browser page's "Favorites": sites the user added themselves come first, followed by the sites in the site registry (visited by the Agent and the user; signed-in ones first).
 * One site (one registrable domain) takes only one cell, and when opened it goes to the shortest host name among them.
 *
 * Only the user's changes are recorded, and the site registry is not touched: removing from favorites merely hides it, and the sign-in state, cookies and the registry the Agent uses all stay as they were
 * (signing out is done under "Website sign-in" on the settings page); adding it back shows it again.
 * Stored in a JSON file in the App's private directory; a broken file restarts from an empty table.
 */
class BrowserFavorites(dir: File) {
    private val file = File(dir, FILE)
    private val _edits = MutableStateFlow(load())

    val edits: StateFlow<FavoriteEdits> = _edits.asStateFlow()

    /** Add to favorites: placed last among those added by the user; a site removed before is shown again. */
    @Synchronized
    fun add(host: String) {
        val h = norm(host) ?: return
        val site = siteKey(h)
        val e = _edits.value
        save(FavoriteEdits(e.pinned.filter { siteKey(it) != site } + h, e.hidden - site))
    }

    /** Remove from favorites: one the user added is dropped, and one that came from the registry is no longer shown. */
    @Synchronized
    fun remove(host: String) {
        val h = norm(host) ?: return
        val site = siteKey(h)
        val e = _edits.value
        save(FavoriteEdits(e.pinned.filter { siteKey(it) != site }, e.hidden + site))
    }

    private fun load(): FavoriteEdits {
        if (!file.isFile) return FavoriteEdits()
        return try {
            val o = Json.parseToJsonElement(file.readText()) as? JsonObject ?: return FavoriteEdits()
            fun list(k: String) = (o[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.let(::norm) }
            FavoriteEdits(list("pinned").distinct(), list("hidden").toSet())
        } catch (e: SerializationException) {
            FavoriteEdits()
        }
    }

    private fun save(e: FavoriteEdits) {
        _edits.value = e
        file.parentFile?.mkdirs()
        val json = buildJsonObject {
            put("pinned", JsonArray(e.pinned.map(::JsonPrimitive)))
            put("hidden", JsonArray(e.hidden.sorted().map(::JsonPrimitive)))
        }.toString()
        // Write a temporary file first and then rename, so being killed half-way does not leave half a file
        val tmp = File(file.parentFile, "$FILE.tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(file)) {
            file.writeText(json)
            tmp.delete()
        }
    }

    companion object {
        /** The grid has at most this many site cells (plus one "+" cell, which makes exactly three rows of four). */
        const val LIMIT = 11
        private const val FILE = "browser_favorites.json"

        private fun norm(host: String): String? {
            val s = host.trim()
            if (s.isEmpty()) return null
            return WebUrlPolicy.host(if ("://" in s) s else "https://$s")
        }

        /** The mark of the same site: the registrable domain, or the host name itself when unsure. */
        fun siteKey(host: String): String = WebUrlPolicy.registrable(host) ?: host

        /** Compose the grid: those added by the user first (in the order added), then in the order of the registry; one cell per site, removed ones are not shown, at most [limit] cells. */
        fun combine(edits: FavoriteEdits, registry: List<SiteEntry>, limit: Int = LIMIT): List<FavoriteSite> {
            val bySite = registry.groupBy { siteKey(it.host) }
            fun loggedIn(site: String) = bySite[site].orEmpty().any { it.loggedInByUser }
            val out = LinkedHashMap<String, FavoriteSite>()
            for (h in edits.pinned) {
                val site = siteKey(h)
                if (site !in out) out[site] = FavoriteSite(h, loggedIn(site))
            }
            for (e in registry) {
                val site = siteKey(e.host)
                if (site in out || site in edits.hidden) continue
                val host = bySite[site].orEmpty().minBy { it.host.length }.host
                out[site] = FavoriteSite(host, loggedIn(site))
            }
            return out.values.take(limit)
        }

        /** Whether the site that [host] belongs to is signed in within Aira (any host name of this site in the registry is signed in). */
        fun loggedIn(registry: List<SiteEntry>, host: String): Boolean {
            val site = siteKey(host)
            return registry.any { it.loggedInByUser && siteKey(it.host) == site }
        }

        /** Whether the site that [host] belongs to is in [sites]. */
        fun contains(sites: List<FavoriteSite>, host: String): Boolean {
            val site = siteKey(host)
            return sites.any { siteKey(it.host) == site }
        }
    }
}
