package com.ganguydhrubo.aira.core.search

import com.ganguydhrubo.aira.core.net.JsonHttp
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response

/**
 * The section shared by every search provider: send the request, turn common HTTP statuses into failures for the model, and read JSON.
 * Each provider's special statuses are recognised first by [special]: it can be a failure (such as SearXNG's 403), or a result (such as the 422 Jina returns for zero hits).
 */
internal object SearchHttp {
    /** A summary is at most this long: the endpoint is not trusted, and a whole page body must not be stuffed into the model's context. */
    private const val MAX_SNIPPET_CHARS = 600

    fun json(body: JsonObject): RequestBody = JsonHttp.json(body)

    suspend fun call(
        client: OkHttpClient,
        request: Request,
        special: (Response) -> WebSearchResult? = { null },
        parse: (JsonObject) -> WebSearchResult,
    ): WebSearchResult = JsonHttp.call(
        client, request, "search", special = special,
        failure = { WebSearchResult.Failure(it.code, it.message, it.retryAfterSeconds) },
        parse = parse,
    )

    fun text(o: JsonObject, name: String): String = JsonHttp.text(o, name)

    /** Results without a URL are dropped; summaries are shortened. */
    fun hit(title: String, url: String, snippet: String): WebSearchHit? =
        if (url.isBlank()) null else WebSearchHit(title, url, snippet.trim().let(::clip))

    /** Shortened by code point: summaries come from an untrusted endpoint, and a surrogate pair such as an emoji must not be cut into half a character. */
    private fun clip(s: String): String =
        if (s.codePointCount(0, s.length) <= MAX_SNIPPET_CHARS) s
        else s.substring(0, s.offsetByCodePoints(0, MAX_SNIPPET_CHARS)) + "…"
}