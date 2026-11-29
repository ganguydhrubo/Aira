package com.ganguydhrubo.aira.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * Whether the browser page uses the mobile or the desktop version of a web page:
 * - The user's own browsing defaults to the mobile version; a site switched to the desktop version under "More" is recorded in [UserSiteModes] and uses the desktop version next time too;
 * - In "Sign in for Aira" (opening a site from Favorites that is not yet signed in) the whole tab follows the identity Aira uses when working ([agentMobile]),
 *   so the cookies left by signing in and the site Aira sees when working are the same version, and Aira is signed in on its side too.
 * The Agent's own tabs do not look here and keep what was remembered per site (desktop version by default).
 */
object BrowserIdentity {
    /** Returns true to use the mobile version. */
    fun mobile(loginForAira: Boolean, agentMobile: Boolean, userDesktop: Boolean): Boolean =
        if (loginForAira) agentMobile else !userDesktop

    /** Opening from Favorites: one not yet signed in goes through "Sign in for Aira". */
    fun loginFlow(site: FavoriteSite): Boolean = !site.loggedIn
}

/**
 * Sites the user switched to the desktop version in the browser page (mobile version by default). Recorded by host name with a leading www. removed; subdomains follow their parent
 * (if example.com is recorded, m.example.com also uses the desktop version). Stored apart from the Agent's, with no effect on each other.
 * Kept in a JSON file in the App's private directory; if broken it starts from an empty table.
 */
class UserSiteModes(dir: File) {
    private val file = File(dir, FILE)
    private val desktop = LinkedHashSet<String>()

    init {
        runCatching {
            if (file.isFile) {
                (Json.parseToJsonElement(file.readText()) as? JsonArray)?.forEach { e ->
                    (e as? JsonPrimitive)?.contentOrNull?.let(::key)?.let { desktop += it }
                }
            }
        }
    }

    @Synchronized
    fun isDesktop(host: String?): Boolean {
        var h = host?.let(::key) ?: return false
        while (true) {
            if (h in desktop) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }

    /** Record which version this site uses; when switching back to the mobile version the record on the parent domain is removed too, otherwise it would still follow the parent. */
    @Synchronized
    fun set(host: String, desktop: Boolean) {
        val k = key(host) ?: return
        if (desktop) this.desktop += k
        else this.desktop.removeAll { k == it || k.endsWith(".$it") }
        save()
    }

    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(JsonArray(desktop.map(::JsonPrimitive)).toString())
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    private companion object {
        const val FILE = "browser_site_modes.json"

        fun key(host: String): String? =
            host.trim().trimEnd('.').lowercase().removePrefix("www.").takeIf { it.isNotEmpty() && ' ' !in it && '/' !in it }
    }
}
