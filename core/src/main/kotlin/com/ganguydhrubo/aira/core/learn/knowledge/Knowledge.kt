package com.ganguydhrubo.aira.core.learn.knowledge

enum class Surface { Android, Web, Desktop }

/** One piece of knowledge for an app (APP.md, [Surface.Android]) or a site (SITE.md, [Surface.Web]). */
data class KnowledgeEntry(
    val name: String,
    val display: String,
    val surface: Surface,
    val packages: List<String>,
    val domains: List<String>,
    val aliases: List<String>,
    val open: String?,
    val description: String,
    val body: String?,
    /** When one app has several package names, maps an alias to its own package name (e.g. "Food Delivery" -> the standalone food-delivery package). */
    val packageAliases: Map<String, String> = emptyMap(),
    /** Pages verified on a real device that open_link can reach directly; the header writes `links: ["name | uri", "name | uri | package", ...]`. */
    val links: List<Link> = emptyList(),
    /** The entry name for the same service on the other surface: an app entry names its site, a site entry names its app. */
    val related: List<String> = emptyList(),
    /** Declaration of site commands (sites only); the script body is fetched by [GuideCatalog.siteCommands]. */
    val commands: List<SiteCommandDecl> = emptyList(),
    /** The body has a trial draft of self-learned, not yet verified app knowledge attached. */
    val trial: Boolean = false,
) {
    /** The name shared by the app and the site of the same service: when a site is linked to an app, the app's name. */
    val service: String get() = if (surface == Surface.Web) related.firstOrNull() ?: name else name
}

/** A directly reachable link; a web link needs [packageName] (which app opens it). */
data class Link(val name: String, val uri: String, val packageName: String? = null)
