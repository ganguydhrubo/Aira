package com.ganguydhrubo.aira.core.search

import com.ganguydhrubo.aira.core.net.NetProxy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A self-hosted SearXNG instance: `GET {instance address}/search?q=&format=json`, results in `results[]`, and the summary takes content.
 * An instance does not turn JSON output on by default and replies 403 when it is off; add json under `search.formats` in settings.yml. This has nothing to do with a key, and is explained separately.
 * SearXNG does not return by count, so here only the first count items are taken.
 */
class SearxngSearch(
    private val base: HttpUrl,
    private val client: OkHttpClient = NetProxy.shared.client(),
) : WebSearch {
    override suspend fun search(query: String, count: Int): WebSearchResult {
        val n = count.coerceIn(1, WebSearch.MAX_COUNT)
        // What is filled in is the instance address; one already written up to /search is accepted too
        // When written as /search/, the last of pathSegments is an empty string, so taking the last non-empty segment avoids joining out /search/search again
        val path = if (base.pathSegments.lastOrNull { it.isNotEmpty() } == "search") base.newBuilder() else base.newBuilder().addPathSegment("search")
        val url = path.addQueryParameter("q", query).addQueryParameter("format", "json").build()
        return SearchHttp.call(client, Request.Builder().url(url).get().build(), special = { response ->
            if (response.code == 403) WebSearchResult.Failure(
                "json_disabled",
                "The SearXNG instance refused JSON output (HTTP 403); its owner must add json to search.formats in settings.yml. Use the browser meanwhile.",
            ) else null
        }) { root -> parse(root, n) }
    }

    private fun parse(root: JsonObject, count: Int): WebSearchResult {
        val results = root["results"] as? JsonArray
            ?: return WebSearchResult.Failure("invalid_response", "The SearXNG response has no results array.")
        return WebSearchResult.Success(results.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            SearchHttp.hit(SearchHttp.text(o, "title"), SearchHttp.text(o, "url"), SearchHttp.text(o, "content"))
        }.take(count))
    }
}
