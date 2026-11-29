package com.ganguydhrubo.aira.settings.ui.models

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptAuth
import com.ganguydhrubo.aira.core.model.chatgpt.SignInException
import com.ganguydhrubo.aira.core.model.chatgpt.SignInFailure
import com.ganguydhrubo.aira.core.model.chatgpt.signInWithChatGpt
import com.ganguydhrubo.aira.core.model.ModelListResult
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.core.model.oauth.AccountSignInException
import com.ganguydhrubo.aira.core.model.oauth.AccountSignInFailure
import com.ganguydhrubo.aira.core.model.oauth.DeviceChallenge
import com.ganguydhrubo.aira.core.model.oauth.OpenRouterAuth
import com.ganguydhrubo.aira.core.model.oauth.XaiAuth
import com.ganguydhrubo.aira.core.model.oauth.signInWithOpenRouter
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.AccountOutcome
import com.ganguydhrubo.aira.settings.DevicePrompt
import com.ganguydhrubo.aira.settings.ModelOptions
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderConfig
import com.ganguydhrubo.aira.settings.chatGptProvider
import com.ganguydhrubo.aira.settings.chatGptRegistration
import com.ganguydhrubo.aira.settings.chatGptSession
import com.ganguydhrubo.aira.settings.connectAccount
import com.ganguydhrubo.aira.settings.connectChatGpt
import com.ganguydhrubo.aira.settings.connectOpenRouter
import com.ganguydhrubo.aira.settings.listModels
import com.ganguydhrubo.aira.settings.openRouterAccount
import com.ganguydhrubo.aira.settings.rememberChatGptClient
import com.ganguydhrubo.aira.settings.signOutAccount
import com.ganguydhrubo.aira.settings.signOutChatGpt
import com.ganguydhrubo.aira.settings.signOutOpenRouter
import com.ganguydhrubo.aira.settings.xaiProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Model settings: ChatGPT and account sign-in, sign-out
/**
 * Open the browser to sign in to ChatGPT; after the callback exchange the token, verify, list models, save (or update) the ChatGPT provider, and return to Aira.
 * When there is no main model yet, pick one of its models as the main model. After the first successful registration, explain once that the plan allowance is in use. On failure state the reason (and record it for diagnostics).
 * Runs in [signIns]: while the user signs in in the browser Aira is in the background and must not follow the UI.
 */
fun ModelSetupViewModel.signInWithChatGpt() {
    val browser = browser ?: return
    if (_state.value.chatGptSignIn == ListState.Running || signIns.running.value) return
    _state.update { it.copy(chatGptSignIn = ListState.Running, chatGptRevokeUnconfirmed = false) }
    signIns.start {
        val (listProblem, first) = try {
            withContext(io) {
                val (hostId, clientId) = store.chatGptRegistration()
                val existing = store.chatGptProvider()
                val session = signInWithChatGpt(
                    store.chatGptAuth, hostId, clientId, existing?.let { store.chatGptSession(it.id) },
                    openBrowser = browser::open, onRegistered = store::rememberChatGptClient,
                    page = { e -> browser.page(e?.let { ModelsCopy.chatGptFailure(it.reason, it.code) }) },
                )
                val listed = store.listModels(ProviderConfig.Kind.ChatGpt, ChatGptAuth.API_BASE, session.accessToken)
                val p = store.connectChatGpt(session, (listed as? ModelListResult.Ok)?.models ?: existing?.models.orEmpty())
                if (!store.roles.value.hasMain) {
                    val options = ModelOptions.ofProvider(p, store.list())
                    (ModelOptions.defaultMain(options) ?: options.firstOrNull()?.id)?.let { m -> use(ModelRole.Main, p, m, options) }
                }
                (listed as? ModelListResult.Failed)?.message to (clientId == null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = e as? SignInException ?: SignInException(SignInFailure.Network, e.message.orEmpty(), e)
            signIns.recordFailure(failure)
            browser.returnToApp()
            _state.update { it.copy(chatGptSignIn = ListState.Failed(ModelsCopy.chatGptFailure(failure.reason, failure.code))) }
            return@start
        }
        browser.returnToApp()
        val id = store.chatGptProvider()?.id
        _state.update {
            snapshot(it.copy(
                chatGptSignIn = ListState.Idle, chatGptWelcome = first, formOpen = false,
                listing = if (listProblem != null && id != null) it.listing + (id to ListState.Failed(listProblem)) else it.listing - id.orEmpty(),
            ))
        }
    }
}

/** Abandon the sign-in in progress (the local callback is closed with it). */
fun ModelSetupViewModel.cancelChatGptSignIn() {
    signIns.cancel()
    _state.update { it.copy(chatGptSignIn = ListState.Idle) }
}

fun ModelSetupViewModel.dismissChatGptWelcome() = _state.update { it.copy(chatGptWelcome = false) }

/**
 * Sign in with an account to xAI or OpenRouter: xAI opens the verified verification page in the browser and leaves a short code in the UI, waiting for the user to confirm;
 * OpenRouter opens the authorisation page and after approval returns to the local callback and exchanges for a Key that belongs to the user.
 * On success list models, save this provider, pick a main model if there is none yet, then open its details page ([ModelSetupUi.signedInProvider]).
 * A failure only states the category and error code (and records it for diagnostics). Like ChatGPT it runs in [signIns]: while the user is in the browser Aira is in the background.
 */
fun ModelSetupViewModel.signInWithAccount(provider: AccountProvider) {
    val browser = browser ?: return
    if (signIns.running.value || _state.value.accountSignIn.running || _state.value.chatGptSignIn == ListState.Running) return
    _state.update { it.copy(accountSignIn = AccountSignInUi(provider = provider, running = true)) }
    val started = signIns.start(
        target = provider.target,
        noticeTitle = tr(R.string.account_signin_notif_title),
        noticeBody = tr(R.string.account_signin_notif_body),
    ) {
        try {
            val (p, failed) = withContext(io) {
                val (p, listed) = when (provider) {
                    AccountProvider.Xai -> connectXai(browser)
                    AccountProvider.OpenRouter -> connectOpenRouter(browser)
                }
                if (!store.roles.value.hasMain) {
                    val options = ModelOptions.ofProvider(p, store.list())
                    (ModelOptions.defaultMain(options) ?: options.firstOrNull()?.id)?.let { m -> use(ModelRole.Main, p, m, options) }
                }
                p to (listed as? ModelListResult.Failed)
            }
            browser.returnToApp()
            _state.update {
                it.copy(listing = if (failed != null) it.listing + (p.id to ListState.Failed(failed.message)) else it.listing - p.id)
            }
            signIns.finishAccount(AccountOutcome(provider.target, providerId = p.id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = e as? AccountSignInException ?: AccountSignInException(AccountSignInFailure.Network, cause = e)
            signIns.recordAccountFailure(provider.name, failure.reason.name, failure.code)
            browser.returnToApp()
            signIns.finishAccount(AccountOutcome(provider.target, failure = ModelsCopy.accountFailure(failure)))
        }
    }
    if (!started) _state.update { it.copy(accountSignIn = AccountSignInUi()) }
}

/** xAI device code sign-in, list models, save (or update) that provider. */
internal suspend fun ModelSetupViewModel.connectXai(browser: SignInBrowser): Pair<Provider, ModelListResult> {
    val session = store.xaiAuth.signIn(openBrowser = browser::open, onChallenge = ::publishDevice)
    val existing = store.xaiProvider()
    val listed = store.listModels(ProviderConfig.Kind.Xai, session.apiBase.ifBlank { XaiAuth.API_BASE }, session.accessToken)
    return store.connectAccount(session, (listed as? ModelListResult.Ok)?.models ?: existing?.models.orEmpty()) to listed
}

/** OpenRouter authorisation exchanges for a Key, lists models, saves (or updates) that provider with the OpenRouter preset. */
internal suspend fun ModelSetupViewModel.connectOpenRouter(browser: SignInBrowser): Pair<Provider, ModelListResult> {
    val key = signInWithOpenRouter(store.openRouterAuth, browser::open, page = { e -> browser.page(e?.let(ModelsCopy::accountFailure)) })
    val existing = store.openRouterAccount()
    val listed = store.listModels(ProviderConfig.Kind.OpenAiCompat, OpenRouterAuth.API_BASE, key)
    return store.connectOpenRouter(key, (listed as? ModelListResult.Ok)?.models ?: existing?.models.orEmpty()) to listed
}

/** Keep the short code in the UI. The sign-in flow opens the browser itself, so it is not opened again here. */
internal fun ModelSetupViewModel.publishDevice(c: DeviceChallenge) {
    val openUrl = c.verificationUriComplete ?: c.verificationUri
    val expiresAt = System.currentTimeMillis() + c.expiresInSec * 1000
    // The UI keeps showing it through signIns.device (a rebuilt UI receives it too)
    signIns.showDevice(DevicePrompt(c.userCode, openUrl, expiresAt))
}

fun ModelSetupViewModel.cancelAccountSignIn() {
    signIns.cancel()
    _state.update { it.copy(accountSignIn = AccountSignInUi()) }
}

fun ModelSetupViewModel.dismissAccountFailure() = _state.update { it.copy(accountSignIn = AccountSignInUi()) }

/** The details page has been opened. */
fun ModelSetupViewModel.signedInShown() = _state.update { it.copy(signedInProvider = null) }

/** Sign out of account sign-in: xAI clears the local token, OpenRouter deletes the local Key; the provider and roles stay and are used again after signing in. */
fun ModelSetupViewModel.signOutAccount(providerId: String) {
    scope.launch {
        withContext(io) {
            val p = store.provider(providerId) ?: return@withContext
            if (p.kind == ProviderConfig.Kind.Xai) store.signOutAccount(providerId) else store.signOutOpenRouter(providerId)
        }
        _state.update { snapshot(it.copy(listing = it.listing - providerId)) }
    }
}

/** Sign out of ChatGPT: sign out on the server and clear the local token; the provider and roles are untouched and are usable again after signing in. */
fun ModelSetupViewModel.signOutChatGpt(providerId: String) {
    scope.launch {
        val revoked = withContext(io) { store.signOutChatGpt(providerId) }
        _state.update { snapshot(it.copy(chatGptRevokeUnconfirmed = !revoked, listing = it.listing - providerId)) }
    }
}
