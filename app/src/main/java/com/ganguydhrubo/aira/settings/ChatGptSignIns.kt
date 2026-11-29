package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.about.Diagnostics
import com.ganguydhrubo.aira.core.model.chatgpt.SignInException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The latest sign-in failure, for diagnostics only: time, failure category, server error code, and a short (redacted) note. */
data class ChatGptSignInFailureRecord(val atMs: Long, val kind: String, val code: String?, val detail: String)

/** Which provider this sign-in is for. The foreground service and UI use it to recognise it after rebuilds, so another provider's sign-in is not shown as ChatGPT. */
enum class SignInTarget { None, ChatGpt, Xai, OpenRouter }

/** The user code, verification page and expiry time shown to the user for device-code sign-in. The device code itself is not kept here. */
data class DevicePrompt(val userCode: String, val openUrl: String, val expiresAtMs: Long = 0)

/**
 * Result of one account sign-in (xAI, OpenRouter): on success the saved provider id, on failure the reason shown to the user.
 * Kept in [ChatGptSignIns] rather than in UI state: the UI may be rebuilt during sign-in, and the result must go to whichever UI is present then.
 */
data class AccountOutcome(val target: SignInTarget, val providerId: String? = null, val failure: String? = null)

/**
 * The in-process holder for account sign-in (ChatGPT, xAI, OpenRouter). Sign-in waits for the user to enter a password and pass two-step verification in an external browser, while Aira is in the background:
 * it runs in the app scope [scope] (UI rebuilds and going to the background do not interrupt it), and at the start calls [keepAlive] to keep the process alive (a foreground service,
 * so the process is not frozen and the local callback has someone to receive it); if that cannot start, only one line is logged and sign-in goes on. The foreground service watches [running] and stops itself when it turns false,
 * so success, failure, cancel and timeout all stop it. Only one sign-in at a time; [cancel] abandons it (the "Cancel" on the notification also goes here).
 */
class ChatGptSignIns(
    private val scope: CoroutineScope,
    private val keepAlive: () -> Unit = {},
    private val log: (String, Throwable) -> Unit = { _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private var job: Job? = null

    /** The latest failure (see [recordFailure]); in memory only. */
    @Volatile var lastFailure: ChatGptSignInFailureRecord? = null
        private set

    /** The latest failure of another account sign-in (xAI, OpenRouter); the note is likewise redacted. */
    @Volatile var lastAccountFailure: ChatGptSignInFailureRecord? = null
        private set

    /** Which provider is in progress; [SignInTarget.None] when no sign-in is running. */
    @Volatile var target: SignInTarget = SignInTarget.None
        private set

    /** Text on the foreground notification; if empty, the two ChatGPT lines are used. */
    @Volatile var noticeTitle: String? = null
        private set

    @Volatile var noticeBody: String? = null
        private set

    private val _device = MutableStateFlow<DevicePrompt?>(null)
    /** The user code currently shown for device-code sign-in; cleared when sign-in ends. After a UI rebuild it lets the UI keep showing it. */
    val device: StateFlow<DevicePrompt?> = _device.asStateFlow()
    val devicePrompt: DevicePrompt? get() = _device.value

    fun showDevice(prompt: DevicePrompt) {
        _device.value = prompt
    }

    private val _outcome = MutableStateFlow<AccountOutcome?>(null)
    /** The result of the latest account sign-in; the UI takes it to show, then calls [consumeOutcome]. */
    val outcome: StateFlow<AccountOutcome?> = _outcome.asStateFlow()

    fun finishAccount(o: AccountOutcome) {
        _outcome.value = o
    }

    fun consumeOutcome(o: AccountOutcome) {
        _outcome.compareAndSet(o, null)
    }

    /** Starts a sign-in and runs [block]; if one is already running, does not start and returns false. */
    fun start(
        target: SignInTarget = SignInTarget.ChatGpt,
        noticeTitle: String? = null,
        noticeBody: String? = null,
        block: suspend CoroutineScope.() -> Unit,
    ): Boolean = synchronized(this) {
        if (_running.value) return false
        this.target = target
        this.noticeTitle = noticeTitle
        this.noticeBody = noticeBody
        _device.value = null
        _outcome.value = null
        _running.value = true
        runCatching(keepAlive).onFailure { log("sign-in keep-alive could not start", it) }
        // The app scope has no exception handler: leaked exceptions are only logged so the process does not crash
        val j = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("sign-in ended with an unexpected error", e)
            }
        }
        job = j
        j.invokeOnCompletion {
            synchronized(this) {
                if (job === j) {
                    job = null
                    _running.value = false
                    this.target = SignInTarget.None
                    _device.value = null
                    this.noticeTitle = null
                    this.noticeBody = null
                }
            }
        }
        true
    }

    fun cancel() {
        synchronized(this) { job }?.cancel()
    }

    fun recordFailure(e: SignInException) {
        val detail = Diagnostics.sanitize(e.message.orEmpty()).take(MAX_DETAIL)
        lastFailure = ChatGptSignInFailureRecord(now(), e.reason.name, e.code, detail)
    }

    /** Subscription account sign-in failed. Only the category and error code are recorded, and the note is redacted again. */
    fun recordAccountFailure(provider: String, reason: String, code: String?) {
        val detail = Diagnostics.sanitize(listOfNotNull(reason, code).joinToString(": ")).take(MAX_DETAIL)
        lastAccountFailure = ChatGptSignInFailureRecord(now(), provider, code, detail)
    }

    private companion object {
        const val MAX_DETAIL = 160
    }
}
