package com.ganguydhrubo.aira.core.model.oauth

import com.ganguydhrubo.aira.core.model.BearerToken
import com.ganguydhrubo.aira.core.model.ModelError
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Why a subscription account sign-in did not succeed. The UI states it in plain words. The exception text has only the category and error code, and no tokens, authorization codes or device codes.
 * [NoSubscription] is the account not having this subscription; [BadIssuer] is the discovered address not being on an allowed host, and the request is not sent.
 */
enum class AccountSignInFailure { Denied, Expired, TimedOut, Rejected, NoSubscription, Network, BadIssuer }

/** [code] is the server's error code (not a secret). */
class AccountSignInException(
    val reason: AccountSignInFailure,
    val code: String? = null,
    cause: Throwable? = null,
) : Exception(buildString {
    append(reason.name)
    if (!code.isNullOrBlank()) append(": ").append(code)
}, cause)

/** The set of tokens obtained by a token exchange. Fields a refresh did not give stay null, and the caller keeps the old ones. */
data class OauthTokens(
    val accessToken: String,
    val refreshToken: String? = null,
    val idToken: String? = null,
    val expiresInSec: Long = 3600,
    val scopes: List<String> = emptyList(),
    /** The interface root obtained; null if not given. */
    val apiBase: String? = null,
)

/** The result of a token exchange. When rejected, [terminal] true means this authorization can no longer be used and should be cleared and signed in again. */
sealed interface OauthTokenResult {
    data class Ok(val tokens: OauthTokens) : OauthTokenResult
    data class Rejected(val code: String, val terminal: Boolean) : OauthTokenResult
    data class Failed(val error: ModelError) : OauthTokenResult
}

/**
 * One account sign-in (currently xAI), stored encrypted the way an API key is.
 * [accessToken] is the access token used to call models, and [refreshToken] is used to get a new one.
 * After sign-out the tokens are cleared, and the account name is kept for people to see.
 */
@Serializable
data class AccountSession(
    val provider: String,
    val accountId: String = "",
    val label: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtMs: Long = 0,
    val scopes: List<String> = emptyList(),
    val apiBase: String = "",
    val clientId: String = "",
    val issuer: String = "",
    /** The token address read from the discovery document at sign-in with its host checked; refresh uses it. Versions saved by older releases do not have it, and refresh then derives it from the issuer. */
    val tokenUrl: String = "",
) {
    val signedIn: Boolean get() = accessToken.isNotEmpty() || refreshToken.isNotEmpty()

    fun signedOut() = copy(accessToken = "", refreshToken = "", expiresAtMs = 0)

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        fun fromJson(text: String?): AccountSession? =
            text?.takeIf { it.isNotBlank() }?.let { runCatching { JSON.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

/**
 * The access token used when calling. When it is about to expire or the previous one was rejected, a new one is obtained through [refresh], and only one exchange happens at a time.
 * The obtained token is [save]d first and then used; [save] also receives the copy from before the exchange, and the store uses it to judge whether the user signed out or signed in again in the meantime (in which case nothing should be written back). When the authorization can no longer be used the tokens are cleared and [ModelError.SignInExpired] is thrown; a temporary network or server error is thrown as usual and the tokens are kept.
 */
class AccountTokens(
    /** Whose sign-in it is (the name in the UI), spoken to the user when the sign-in becomes invalid. */
    private val account: String,
    private val refresh: suspend (AccountSession) -> OauthTokenResult,
    private val load: () -> AccountSession?,
    private val save: (before: AccountSession, after: AccountSession) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val refreshAheadMs: Long = 5 * 60_000L,
) : BearerToken {
    private val lock = Mutex()
    override val refreshable: Boolean get() = true

    override suspend fun get(fresh: Boolean): String = lock.withLock {
        val s = load()?.takeIf { it.signedIn } ?: throw ModelError.SignInExpired(account)
        if (!fresh && s.accessToken.isNotEmpty() && now() < s.expiresAtMs - refreshAheadMs) return@withLock s.accessToken
        when (val r = refresh(s)) {
            is OauthTokenResult.Ok -> {
                val t = r.tokens
                val next = s.copy(
                    accessToken = t.accessToken,
                    refreshToken = t.refreshToken ?: s.refreshToken,
                    expiresAtMs = now() + t.expiresInSec * 1000,
                    scopes = t.scopes.ifEmpty { s.scopes },
                    apiBase = t.apiBase ?: s.apiBase,
                )
                save(s, next)
                next.accessToken
            }
            is OauthTokenResult.Rejected -> {
                if (r.terminal) {
                    save(s, s.signedOut())
                    throw ModelError.SignInExpired(account)
                }
                throw ModelError.Auth()
            }
            is OauthTokenResult.Failed -> throw r.error
        }
    }
}
