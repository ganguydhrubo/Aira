package com.ganguydhrubo.aira.core.search

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One web search result; the body is only untrusted material and must not be taken as an instruction. */
data class WebSearchHit(val title: String, val url: String, val snippet: String)

sealed interface WebSearchResult {
    data class Success(val hits: List<WebSearchHit>) : WebSearchResult
    data class Failure(val code: String, val message: String, val retryAfterSeconds: Long? = null) : WebSearchResult
}

/** The web search port. The implementation is provided according to the provider the user chose (see [WebSearchProvider]); when it is not configured, no search tool is offered. */
interface WebSearch {
    suspend fun search(query: String, count: Int): WebSearchResult

    companion object {
        /** At most how many are asked for at a time: each provider's cap differs, so this one is used uniformly, so as not to send too much untrusted content into the model's context. */
        const val MAX_COUNT = 10

        /** Accepts only HTTP(S), with no query or fragment of its own in the address and no username or password, to avoid clashing with the request parameters. */
        fun parseEndpoint(raw: String): HttpUrl? = raw.trim().toHttpUrlOrNull()?.takeIf {
            (it.scheme == "https" || it.scheme == "http") && it.query == null && it.fragment == null &&
                it.username.isEmpty() && it.password.isEmpty()
        }
    }
}
