package com.ganguydhrubo.aira.core.model.oauth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * PKCE (RFC 7636) and the random values for callback checking. Newly generated at every sign-in and never saved to disk.
 * The verifier is 32 random bytes written in base64url (43 characters, within the 43-128 the specification requires, and all characters are in the allowed range).
 */
object Pkce {
    private val random = SecureRandom()

    /** A new verifier (code_verifier). */
    fun verifier(bytes: Int = 32): String = randomString(bytes)

    /** S256: the SHA-256 of the verifier, base64url without padding. */
    fun challenge(verifier: String): String =
        b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    /** A random string carried back unchanged in the callback, used to recognise whether it is this sign-in (state). */
    fun state(): String = randomString(24)

    private fun randomString(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).let(::b64url)

    private fun b64url(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
}
