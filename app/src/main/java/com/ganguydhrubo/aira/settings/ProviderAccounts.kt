package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptAuth
import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptSession
import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptTokens
import com.ganguydhrubo.aira.core.model.oauth.AccountSession
import com.ganguydhrubo.aira.core.model.oauth.AccountTokens
import com.ganguydhrubo.aira.core.model.oauth.OauthTokenResult
import com.ganguydhrubo.aira.core.model.oauth.OpenRouterAuth
import com.ganguydhrubo.aira.core.model.oauth.XaiAuth
import com.ganguydhrubo.aira.core.model.ListedModel
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import com.ganguydhrubo.aira.settings.ProviderStore.Companion.CHATGPT_NAME
import com.ganguydhrubo.aira.settings.ProviderStore.Companion.XAI_NAME
import com.ganguydhrubo.aira.settings.ProviderStore.Companion.OPENROUTER_NAME
import com.ganguydhrubo.aira.settings.ProviderStore.Companion.OPENROUTER_SIGN_IN
import com.ganguydhrubo.aira.settings.ProviderStore.Companion.XAI_ACCOUNT
import com.ganguydhrubo.aira.settings.ProviderStore.Companion.get

// Provider storage: ChatGPT, xAI, OpenRouter account sign-in and token refresh
/** The ChatGPT provider's sign-in (stored in the same place as the API key, also encrypted); null if there is none or it cannot be decrypted. */
fun ProviderStore.chatGptSession(providerId: String): ChatGptSession? = ChatGptSession.fromJson(providerKey(providerId))

/** The connected ChatGPT provider (only one). */
fun ProviderStore.chatGptProvider(): Provider? = _providers.value.firstOrNull { it.kind == ProviderConfig.Kind.ChatGpt }

/** Sign-in succeeded: saves the sign-in and the listed models; if a ChatGPT provider already exists, that one is updated. */
fun ProviderStore.connectChatGpt(session: ChatGptSession, models: List<ListedModel>): Provider = synchronized(this) {
    connect(CHATGPT_NAME, ProviderConfig.Kind.ChatGpt, ChatGptAuth.API_BASE, session.toJson(), models) }

/**
 * Sign out: first revoke the refresh token on the server (cleared anyway if it cannot be confirmed), then clear the token on this device; the registration (client_id) and account are kept and reused on the next sign-in.
 * Returns whether the server confirmed the revocation. The provider and its models and roles are untouched.
 */
suspend fun ProviderStore.signOutChatGpt(providerId: String): Boolean {
    val s = chatGptSession(providerId) ?: return true
    val revoked = s.refreshToken.isEmpty() || chatGptAuth.revoke(s.clientId, s.refreshToken)
    saveChatGptSession(providerId, s.signedOut())
    return revoked
}

/**
 * This device's local identifier on ChatGPT's side and the registered client_id. The identifier is generated on first use and never changes afterwards; the client_id is recorded after registration,
 * kept after sign-out (reused on the next sign-in, with no repeated registration), and forgotten when the ChatGPT provider is deleted. Neither is a secret, so both are stored in plain text.
 */
fun ProviderStore.chatGptRegistration(): Pair<String, String?> {
    return synchronized(this) {
        val saved = runCatching { json.parseToJsonElement(chatGptHostFile.readText()).jsonObject }.getOrNull()
        val host = saved?.get("hostId")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val client = saved?.get("clientId")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        if (host != null) return host to client
        val fresh = ChatGptAuth.newHostId()
        writeAtomically(chatGptHostFile, buildJsonObject { put("hostId", fresh) }.toString())
        return fresh to null
    }
}

/** Records the registered client_id (recorded before the token exchange, so if the exchange fails it need not register again next time). */
fun ProviderStore.rememberChatGptClient(clientId: String) {
    synchronized(this) {
        val host = chatGptRegistration().first
        writeAtomically(chatGptHostFile, buildJsonObject { put("hostId", host); put("clientId", clientId) }.toString())
    }
}

internal fun ProviderStore.saveChatGptSession(providerId: String, session: ChatGptSession) {
    synchronized(this) {
        if (provider(providerId) != null) setKey(providerId, session.toJson())
    }
}

internal fun ProviderStore.tokensFor(providerId: String): ChatGptTokens = synchronized(chatGptTokens) {
    chatGptTokens.getOrPut(providerId) {
        ChatGptTokens(chatGptAuth, { chatGptSession(providerId) }, { saveChatGptSession(providerId, it) })
    }
}

/** The subscription account's sign-in (stored in the same place as the API key, also encrypted); null if there is none or it cannot be decrypted. */
fun ProviderStore.accountSession(providerId: String): AccountSession? = AccountSession.fromJson(providerKey(providerId))

fun ProviderStore.xaiProvider(): Provider? = _providers.value.firstOrNull { it.kind == ProviderConfig.Kind.Xai }

/**
 * Sign-in succeeded: saves the sign-in and the listed models. An account sign-in has only one provider; signing in again updates it.
 */
fun ProviderStore.connectAccount(session: AccountSession, models: List<ListedModel>): Provider {
    return synchronized(this) {
        val (name, kind, base) = when (session.provider) {
            XaiAuth.PROVIDER -> Triple(XAI_NAME, ProviderConfig.Kind.Xai, XaiAuth.API_BASE)
            else -> throw IllegalArgumentException("unknown account provider")
        }
        val existing = _providers.value.firstOrNull { it.kind == kind }
        if (existing == null) return connect(name, kind, base, session.toJson(), models)
        val p = existing.copy(name = name, baseUrl = base, models = models)
        _providers.value = _providers.value.map { if (it.id == p.id) p else it }
        _configs.value = _configs.value.map { if (it.providerId == p.id) it.copy(baseUrl = base, name = name) else it }
        setKey(p.id, session.toJson())
        writeConfig()
        return p
    }
}

/** Sign out: clears only the token on this phone. The authorisation in the xAI account must be disconnected by the user in xAI's settings. */
fun ProviderStore.signOutAccount(providerId: String) {
    synchronized(this) {
        val s = accountSession(providerId) ?: return
        saveAccount(providerId, s.signedOut())
    }
}

internal fun ProviderStore.saveAccount(providerId: String, session: AccountSession) {
    synchronized(this) {
        if (provider(providerId) == null) return
        setKey(providerId, session.toJson())
        val base = session.apiBase
        if (base.isNotBlank() && provider(providerId)?.baseUrl != base) {
            _providers.value = _providers.value.map { if (it.id == providerId) it.copy(baseUrl = base) else it }
            _configs.value = _configs.value.map { if (it.providerId == providerId) it.copy(baseUrl = base) else it }
            writeConfig()
        }
    }
}

/** The provider connected through an OpenRouter account authorisation; null if none. */
fun ProviderStore.openRouterAccount(): Provider? = _providers.value.firstOrNull { it.signIn == OPENROUTER_SIGN_IN }

/**
 * The authorisation exchanged for a key: saved per the OpenRouter preset as an ordinary OpenAI-compatible provider (the key is encrypted as usual), marked as coming from authorisation.
 * If a provider that came from authorisation already exists, it is updated; an OpenRouter where the user typed their own key is untouched, and the two coexist.
 */
fun ProviderStore.connectOpenRouter(apiKey: String, models: List<ListedModel>): Provider = synchronized(this) {
    connect(OPENROUTER_NAME, ProviderConfig.Kind.OpenAiCompat, OpenRouterAuth.API_BASE, apiKey, models, signIn = OPENROUTER_SIGN_IN) }

/** Sign out of OpenRouter: deletes the key on this phone; the provider, models and roles are kept. The key on OpenRouter's side must be deleted by the user on the Keys page. */
fun ProviderStore.signOutOpenRouter(providerId: String) {
    synchronized(this) {
        if (provider(providerId)?.signIn == OPENROUTER_SIGN_IN && providerId in keys) setKey(providerId, "")
    }
}

/**
 * Writes the refreshed token back, provided the stored sign-in has not changed in the meantime: the token exchange waits on the network, and the user may have signed out or signed in again,
 * in which case the old refresh result must not overwrite it (otherwise a sign-out would be quietly signed back in, or a new sign-in would be displaced by the old token).
 */
internal fun ProviderStore.saveRefreshed(providerId: String, before: AccountSession, after: AccountSession) {
    synchronized(this) {
        val now = accountSession(providerId) ?: return
        if (now.refreshToken != before.refreshToken || now.accessToken != before.accessToken) return
        saveAccount(providerId, after)
    }
}

internal fun ProviderStore.accountTokensFor(providerId: String): AccountTokens = synchronized(accountTokens) {
    accountTokens.getOrPut(providerId) {
        AccountTokens(
            account = XAI_ACCOUNT,
            refresh = { session ->
                when (session.provider) {
                    XaiAuth.PROVIDER -> xaiAuth.refresh(session)
                    else -> OauthTokenResult.Rejected("unknown", terminal = true)
                }
            },
            load = { accountSession(providerId) },
            save = { before, after -> saveRefreshed(providerId, before, after) },
        )
    }
}
