package com.ganguydhrubo.aira.cap.web

/**
 * The blob content (base64) handed back by the page in segments. The length the page reports, each segment's length and the cumulative length are all not trusted:
 * a reported length over the base64 limit converted from [maxBytes] (4 characters per 3 bytes, plus a padding margin) is refused before any allocation;
 * nothing is allocated in advance by the reported length; each segment is at most [chunk] characters, and the cumulative total does not exceed the reported length.
 */
internal class BlobChunks(private val declared: Int, private val maxBytes: Long, private val chunk: Int = CHUNK) {
    sealed interface Outcome {
        class Ok(val bytes: ByteArray) : Outcome
        class Failed(val error: String) : Outcome
    }

    private val sb = StringBuilder()

    /** Whether the reported length can be accepted; when it cannot, the reason is given. */
    fun refusal(): String? = when {
        declared < 0 -> UNREADABLE
        declared > maxBase64(maxBytes) -> WebDownloads.TOO_LARGE
        else -> null
    }

    val received: Int get() = sb.length
    val complete: Boolean get() = sb.length >= declared

    /** Accepts one segment; when it is too long or goes over the reported length the failure reason is given. */
    fun add(part: String): String? {
        if (part.length > chunk) return UNREADABLE
        if (sb.length.toLong() + part.length > declared) return UNREADABLE
        sb.append(part)
        return null
    }

    fun finish(): Outcome {
        val bytes = runCatching { java.util.Base64.getDecoder().decode(sb.toString()) }.getOrNull() ?: return Outcome.Failed(UNREADABLE)
        if (bytes.size > maxBytes) return Outcome.Failed(WebDownloads.TOO_LARGE)
        return Outcome.Ok(bytes)
    }

    companion object {
        /** Consistent with BLOB_CHUNK in page.js. */
        const val CHUNK = 1 shl 20
        const val UNREADABLE = "unreadable"

        fun maxBase64(maxBytes: Long): Long = maxBytes * 4 / 3 + 8
    }
}
