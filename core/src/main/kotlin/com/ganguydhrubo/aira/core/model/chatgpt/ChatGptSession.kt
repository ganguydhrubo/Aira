package com.ganguydhrubo.aira.core.model.chatgpt

import com.ganguydhrubo.aira.core.model.BearerToken
import com.ganguydhrubo.aira.core.model.oauth.LoopbackCallback
import com.ganguydhrubo.aira.core.model.ModelError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The sign-in of one ChatGPT account: the [clientId] given at registration, the checked identity ([sub], [email]) and the tokens.
 * The whole is stored encrypted the way an API key is. After sign-out the tokens are cleared ([signedIn] is false), the registration and identity are kept, and signing in again reuses the same client_id.
 */
@Serializable
data class ChatGptSession(
    val clientId: String,
    val sub: String,
    val email: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val idToken: String = "",
    val expiresAtMs: Long = 0,
    val scopes: List<String> = emptyList(),
) {
    val signedIn: Boolean get() = accessToken.isNotEmpty() || refreshToken.isNotEmpty()

    /** The user agreed to calls using the plan quota. */
    val planUsage: Boolean get() = ChatGptAuth.PLAN_SCOPE in scopes

    fun signedOut() = copy(accessToken = "", refreshToken = "", idToken = "", expiresAtMs = 0)

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        fun fromJson(text: String?): ChatGptSession? =
            text?.takeIf { it.isNotBlank() }?.let { runCatching { JSON.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

/**
 * The access token used when calling: when it is about to expire (less than [refreshAheadMs]) or was rejected ([BearerToken.get] fresh), the refresh token is used to get a new set,
 * and the new refresh token is saved together with the access token ([save]). Only one exchange happens at a time (a refresh token is void after one exchange, and concurrent exchanges knock each other out).
 * When the refresh token can no longer be used: the tokens are cleared and [ModelError.SignInExpired] is thrown (sign in again is needed); a temporary network or server error is thrown as usual and the tokens are kept.
 */
class ChatGptTokens(
    private val auth: ChatGptAuth,
    private val load: () -> ChatGptSession?,
    private val save: (ChatGptSession) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val refreshAheadMs: Long = 5 * 60_000L,
) : BearerToken {
    private val lock = Mutex()
    override val refreshable: Boolean get() = true

    override suspend fun get(fresh: Boolean): String = lock.withLock {
        val s = load()?.takeIf { it.signedIn } ?: throw ModelError.SignInExpired()
        if (!fresh && s.accessToken.isNotEmpty() && now() < s.expiresAtMs - refreshAheadMs) return@withLock s.accessToken
        if (s.refreshToken.isEmpty()) {
            save(s.signedOut())
            throw ModelError.SignInExpired()
        }
        when (val r = auth.refresh(s.clientId, s.refreshToken)) {
            is TokenResult.Ok -> {
                val t = r.tokens
                val next = s.copy(
                    accessToken = t.accessToken,
                    refreshToken = t.refreshToken ?: s.refreshToken,
                    idToken = t.idToken ?: s.idToken,
                    expiresAtMs = now() + t.expiresInSec * 1000,
                    scopes = t.scopes.ifEmpty { s.scopes },
                )
                save(next)
                if (!next.planUsage) throw ModelError.ChatGptNotEligible()
                next.accessToken
            }
            is TokenResult.Rejected -> {
                if (r.terminal) {
                    save(s.signedOut())
                    throw ModelError.SignInExpired()
                }
                // The client configuration is wrong and the like: retrying does not help, but it is not a token expiry either, so nothing is cleared
                throw ModelError.Auth()
            }
            is TokenResult.Failed -> throw r.error
        }
    }
}

/**
 * Runs the sign-in: open the local callback -> [openBrowser] opens the authorization page -> wait for the callback -> check -> exchange tokens -> verify the ID token -> see whether the plan quota was granted.
 * The result web page is returned to the browser only after these steps following the callback (at most [finishTimeoutMs]) are done: [page] receiving null is success, otherwise it is the reason for failure.
 * [clientId] is the one registered before (null the first time; after successful registration it is handed out through [onRegistered] and should be saved before the token exchange);
 * [previous] is the last sign-in (used to carry the ID token and email, saving the account choice). Failure throws [SignInException].
 */
suspend fun signInWithChatGpt(
    auth: ChatGptAuth,
    hostId: String,
    clientId: String?,
    previous: ChatGptSession?,
    openBrowser: (String) -> Unit,
    onRegistered: (String) -> Unit,
    page: (SignInException?) -> String,
    timeoutMs: Long = 5 * 60_000L,
    finishTimeoutMs: Long = 20_000L,
    now: () -> Long = System::currentTimeMillis,
): ChatGptSession {
    var outcome: Result<ChatGptSession>? = null
    LoopbackCallback.open().use { cb ->
        val attempt = auth.newAttempt(cb.redirectUri)
        val hint = previous?.takeIf { it.signedIn && it.clientId == clientId }
        openBrowser(auth.authorizeUrl(attempt, clientId, hostId, hint?.idToken, previous?.email?.takeIf { clientId != null }))
        cb.await(timeoutMs, { it["state"] == attempt.state }) { params ->
            val r = finishSignIn(finishTimeoutMs) { completeSignIn(auth, params, attempt, clientId, onRegistered, now) }
            outcome = r
            page(r.exceptionOrNull() as SignInException?)
        } ?: throw SignInException(SignInFailure.TimedOut)
    }
    return outcome!!.getOrThrow()
}

/** The steps after the callback is done, at most [timeoutMs]: a timeout counts as unreachable; other exceptions are all turned into [SignInException]; cancellation is thrown outward as usual. */
private suspend fun finishSignIn(timeoutMs: Long, block: suspend () -> ChatGptSession): Result<ChatGptSession> = try {
    Result.success(withTimeout(timeoutMs) { block() })
} catch (e: TimeoutCancellationException) {
    Result.failure(SignInException(SignInFailure.Network, "no answer in ${timeoutMs / 1000}s", e))
} catch (e: CancellationException) {
    throw e
} catch (e: SignInException) {
    Result.failure(e)
} catch (e: Exception) {
    Result.failure(SignInException(SignInFailure.Network, e.message.orEmpty(), e))
}

private suspend fun completeSignIn(
    auth: ChatGptAuth,
    params: Map<String, String>,
    attempt: SignInAttempt,
    clientId: String?,
    onRegistered: (String) -> Unit,
    now: () -> Long,
): ChatGptSession {
    val (code, issued) = auth.readCallback(params, attempt, clientId)
    if (issued != clientId) onRegistered(issued)
    val tokens = when (val r = auth.exchange(issued, code, attempt)) {
        is TokenResult.Ok -> r.tokens
        is TokenResult.Rejected -> throw ChatGptAuth.rejected(r)
        is TokenResult.Failed -> throw SignInException(SignInFailure.Network, r.error.message.orEmpty(), r.error)
    }
    val idToken = tokens.idToken ?: throw SignInException(SignInFailure.IdToken, "no id_token")
    val who = auth.verifyIdToken(idToken, issued, attempt.nonce)
    if (ChatGptAuth.PLAN_SCOPE !in tokens.scopes) throw SignInException(SignInFailure.NoPlanScope, "scope", code = "no_plan_scope")
    return ChatGptSession(
        clientId = issued, sub = who.sub, email = who.email,
        accessToken = tokens.accessToken, refreshToken = tokens.refreshToken.orEmpty(), idToken = idToken,
        expiresAtMs = now() + tokens.expiresInSec * 1000, scopes = tokens.scopes,
    )
}
