package com.ganguydhrubo.aira.core.learn.knowledge

/**
 * Which site knowledge a hostname belongs to: by the entry's domains, it matches when the hostname equals a domain or is a subdomain of it;
 * when several match, the one with the longest matching domain (the most specific, e.g. shop.example.com beats example.com) is taken.
 * Injecting site knowledge (KnowledgeStore.byDomain) and finding site commands (GuideCatalog.siteCommands) both use it, so both sides recognise the same entry.
 */
object SiteMatch {
    /** The length of the longest domain in [domains] that matches [host]; null when none matches. */
    fun score(host: String, domains: List<String>): Int? {
        val h = host.lowercase().removePrefix("www.")
        return domains.map { it.lowercase() }.filter { h == it || h.endsWith(".$it") }.maxOfOrNull { it.length }
    }

    /** Those in [items] that match [host] most specifically (ties are all kept, order unchanged); empty when none matches. */
    fun <T> best(host: String, items: List<T>, domains: (T) -> List<String>): List<T> {
        val scored = items.mapNotNull { i -> score(host, domains(i))?.let { i to it } }
        val top = scored.maxOfOrNull { it.second } ?: return emptyList()
        return scored.filter { it.second == top }.map { it.first }
    }
}
