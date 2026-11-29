package com.ganguydhrubo.aira.core.model

import okhttp3.Request
import java.util.UUID

/**
 * The outward session id of a conversation: every request of the same conversation (main model, image reading, light, titling, checking, intent, the wrap-up after stop) uses the same one,
 * and the provider uses it to route requests to one place and reuse the prompt cache. It is derived from the conversation id (UUID v3, irreversible), and the conversation id itself is not sent out.
 * Requests that belong to no conversation (connection test, listing models) use a new id from [fresh] each time.
 */
@JvmInline
value class ModelSession(val id: String) {
    companion object {
        fun of(conversationId: String): ModelSession =
            ModelSession(UUID.nameUUIDFromBytes("aira-conversation:$conversationId".toByteArray()).toString())

        fun fresh(): ModelSession = ModelSession(UUID.randomUUID().toString())
    }
}

/** The headers every request to the model service carries; the key's header is added by each adapter itself. */
object ClientHeaders {
    /**
     * [userAgent] says which Aira version it is (given by the app; core does not write a version number); [sessionHeader] is the header name where the provider declares the session id goes,
     * and when it is not declared (null or empty) no session id is sent.
     */
    fun of(userAgent: String, sessionHeader: String?, session: ModelSession): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        if (!sessionHeader.isNullOrBlank()) put(sessionHeader.trim(), session.id)
    }
}

internal fun Request.Builder.withHeaders(headers: Map<String, String>): Request.Builder =
    apply { headers.forEach { (k, v) -> headerOrReject(k, v) } }
