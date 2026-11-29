package com.ganguydhrubo.aira.core.model

/** The upstream rejected this key: the HTTP status (429 rate limit; 401/403 invalid or banned) and the cooldown it suggests. */
data class KeyRejection(val status: Int, val retryAfterMs: Long?)

/**
 * One logical request rotates through the key pool: when the result of [send] is judged by [rejectionOf] to be "this key was rejected", [rejected] is called first
 * (the wiring records a 429 cooldown or a 401/403 exhaustion by status code), then [nextKey] is asked for the next key to resend; each key is tried at most once,
 * and when the pool has no other usable key the last result is handed back as it is. Budget, cancellation and network errors are not handled here.
 */
suspend fun <T> withKeyRotation(
    nextKey: () -> String?,
    rejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)?,
    rejectionOf: (T) -> KeyRejection?,
    send: suspend (String?) -> T,
): T {
    var key = nextKey()
    val attempted = mutableSetOf(key)
    while (true) {
        val result = send(key)
        val rejection = rejectionOf(result) ?: return result
        if (key == null || rejected == null) return result
        rejected(key, rejection.retryAfterMs, rejection.status)
        val next = nextKey()
        if (next.isNullOrBlank() || !attempted.add(next)) return result
        key = next
    }
}

/** The chat adapter's route: judges rejection by the raw HTTP status. The rejection callback carries the status code, from which the wiring tells a 429 cooldown from a 401/403 exhaustion. */
internal suspend fun requestWithKeyRotation(
    nextKey: () -> String?,
    rejected: ((String, Long?, Int) -> Unit)?,
    send: suspend (String?) -> RawResponse,
): RawResponse = withKeyRotation(nextKey, rejected, { response ->
    if (response.status in REJECTED_KEY_STATUSES) {
        KeyRejection(response.status, HttpSupport.retryAfterMs(response.retryAfter, response.body))
    } else null
}, send)

/**
 * In failures already mapped to [ModelError] and thrown (speech transcription, reading aloud and other calls that do not go through [RawResponse]), whether "this key was rejected".
 * Looks along the cause chain: the speech layer wraps the [ModelError] once more before throwing. It recognises the same three statuses as [requestWithKeyRotation].
 */
fun keyRejectionOf(error: Throwable): KeyRejection? = generateSequence(error) { it.cause }
    .take(MAX_CAUSE_DEPTH)
    .firstNotNullOfOrNull { cause ->
        when (cause) {
            is ModelError.RateLimited -> KeyRejection(429, cause.retryAfterMs)
            is ModelError.Auth -> KeyRejection(401, null)
            is ModelError.Server -> cause.status.takeIf { it in REJECTED_KEY_STATUSES }?.let { KeyRejection(it, null) }
            else -> null
        }
    }

private val REJECTED_KEY_STATUSES = setOf(401, 403, 429)
private const val MAX_CAUSE_DEPTH = 8
