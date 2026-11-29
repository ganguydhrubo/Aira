package com.ganguydhrubo.aira.core.search

/**
 * Which service provides web search. Each one's request style and reply format differ, with no common convention, so each provider is implemented separately and there is no "custom endpoint":
 * to connect another search, you can host your own SearXNG (which can itself aggregate dozens of search engines), or connect an MCP server that provides a search tool.
 * The hosted services have fixed addresses and need only a key; SearXNG takes the instance address and needs no key. [wire] is saved in settings, and can only be added to, never renamed or removed.
 */
enum class WebSearchProvider(val wire: String) {
    /** Google Search grounding via Gemini API (`tools: [{googleSearch: {}}]`). */
    Google("google"),
    /** You.com: without a key it uses the free interface (100 a day), and with a key it uses the paid interface. */
    You("you"),
    /** Jina search (s.jina.ai): a key is required. */
    Jina("jina"),
    /** Exa search (api.exa.ai): a key is required. */
    Exa("exa"),
    /** DeepSeek search (api.deepseek.com/v1/tools/search): a key is required, and it is the same DeepSeek API Key as the one used for chat. */
    DeepSeek("deepseek"),
    /** A self-hosted SearXNG instance: fill in the instance address, no key needed; the instance must have JSON output turned on. */
    SearXNG("searxng");

    /** The user must fill in an address: the SearXNG instance address. */
    val needsEndpoint: Boolean get() = this == SearXNG

    /** Has a key box. */
    val takesKey: Boolean get() = this != SearXNG && this != Google

    /** Cannot be used without a key, and cannot be saved without one either. */
    val keyRequired: Boolean get() = this == Jina || this == Exa || this == DeepSeek

    /** Whether this provider is usable according to [endpoint], [apiKey] and [groundingAvailable]; null if usable. */
    fun problem(endpoint: String, apiKey: String, groundingAvailable: Boolean = true): Problem? = when {
        this == Google && !groundingAvailable -> Problem.UnsupportedProvider
        needsEndpoint && WebSearch.parseEndpoint(endpoint) == null -> Problem.Endpoint
        keyRequired && apiKey.isBlank() -> Problem.Key
        else -> null
    }

    enum class Problem { Endpoint, Key, UnsupportedProvider }

    companion object {
        /** The value saved in settings; null if it cannot be recognised. */
        fun of(wire: String?): WebSearchProvider? = entries.firstOrNull { it.wire == wire }
    }
}
