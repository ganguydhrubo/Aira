package com.ganguydhrubo.aira.core.learn.knowledge

import com.ganguydhrubo.aira.core.net.UrlHost

/**
 * Facts for choosing a channel: installed package names, hostnames of sites logged in within Aira, whether the built-in browser can be used,
 * and hostnames of sites where a human verification or access block was recently hit within Aira.
 */
data class ChannelFacts(
    val installed: Set<String>,
    val loggedInSites: Set<String>,
    val webAvailable: Boolean,
    val challengedSites: Set<String> = emptySet(),
)

/** The one line "Available channels" at the start of a task: the code only gives facts, and the model decides which to use according to the web rules. */
object ChannelAdvisor {
    private const val HEADER = "Available channels: "
    /** Only the first few are listed, about the same as the number of reference documents injected per task at most. */
    private const val MAX_CHANNELS = 3

    /**
     * Example: "Available channels: Example Shop — app: installed (com.example.shop), known way to do it in the app; web: shop.example.com, known way to do it on the web, signed in within Aira (m.shop.example.com)".
     * [entries] are in match order, and only the first [MAX_CHANNELS] channels are taken. Null when there is nothing to say.
     */
    fun line(entries: List<KnowledgeEntry>, skills: GuideCatalog?, facts: ChannelFacts): String? {
        val parts = entries.groupBy { it.service }.mapNotNull { (name, same) -> channel(name, same, skills, facts) }.take(MAX_CHANNELS)
        if (parts.isEmpty()) return null
        return HEADER + parts.joinToString(" | ")
    }

    private fun channel(name: String, same: List<KnowledgeEntry>, skills: GuideCatalog?, facts: ChannelFacts): String? {
        val packages = same.flatMap { it.packages }.distinct()
        // The site name linked from an app entry is the site's main domain
        val domains = same.flatMap { it.domains + if (it.surface == Surface.Android) it.related else emptyList() }.map { it.trim().lowercase().removePrefix("www.") }.filter { it.isNotEmpty() }.distinct()
        val app = if (packages.isEmpty()) null else {
            val state = packages.firstOrNull { it in facts.installed }?.let { "app: installed ($it)" } ?: "app: not installed"
            if (skills?.hasRoute(name, "android") == true) "$state, known way to do it in the app" else state
        }
        val web = domains.firstOrNull()?.takeIf { facts.webAvailable }?.let { d ->
            fun ofSite(hosts: Set<String>) = hosts.firstOrNull { s -> domains.any { dd -> UrlHost.sameSite("https://$dd", "https://$s") } }
            val loggedIn = ofSite(facts.loggedInSites)
            val challenged = ofSite(facts.challengedSites)
            val notes = listOfNotNull(
                "known way to do it on the web".takeIf { skills?.hasRoute(name, "browser") == true },
                loggedIn?.let { "signed in within Aira ($it)" },
                challenged?.let { "recently hit a verification or block here ($it); the user can clear this site's data in settings" },
            )
            (listOf("web: $d") + notes).joinToString(", ")
        }
        if (app == null && web == null) return null
        return "${same.first().display} — " + listOfNotNull(app, web).joinToString("; ")
    }
}
