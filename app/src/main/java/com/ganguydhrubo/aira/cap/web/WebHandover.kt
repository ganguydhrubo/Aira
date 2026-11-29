package com.ganguydhrubo.aira.cap.web

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import com.ganguydhrubo.aira.takeover.HandoverActivity
import com.ganguydhrubo.aira.task.TaskService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Web handover: moves the **same** WebView from the background host into [WebTakeoverPage] on the main screen for the user to operate, and puts it back when done.
 * The page state (forms, scroll, one-time tokens in a login flow) is kept as is. At most one handover at a time in a process.
 *
 * Two uses:
 * - Task handover ([show]): the buttons on the UI are handed to the task service through [Session.onAction] (done / I did it myself / cancel the task / the Back key leaves it for now);
 *   on handing back the handover state machine calls [end], gets the number of operations and the page title during the handover, and the view goes back to [Session.home].
 * - Login from settings ([showLogin]): opens a new visible tab with only "Done"; on done it takes a look at the page, and if it is not seen to be still logged out the site is recorded as logged in.
 * When a task handover is handed back it is recorded only if the page is seen to be logged in ([LoginProbe]), and not recorded if it is not seen (the user may have handled only a captcha).
 */
object WebHandover {
    enum class Action { HandBack, FinishedMyself, Cancel, PutAside, Done }

    /**
     * One handover. When [home] is null there is no background host (login from settings), and the tab is destroyed at the end. A null [reason] means the login-from-settings mode.
     * [message] is a sentence for the user (carrying the payment information when there is any).
     */
    class Session internal constructor(
        val tab: WebTab,
        val home: WebHost?,
        val reason: String?,
        val message: String?,
        val waitKey: Int,
        val onAction: (Action) -> Unit,
    ) {
        /** The number of touches and key presses the user made on the page in the handover UI. */
        @Volatile var inputs: Int = 0
            internal set

        /** The page address and title that the handover UI records at any time on the main thread: at the end it may be on another thread and cannot read the WebView. */
        @Volatile var url: String? = null
            internal set
        @Volatile var title: String? = null
            internal set
        val loginMode: Boolean get() = reason == null
    }

    private val main = Handler(Looper.getMainLooper())
    /** The limit of waiting for the page to answer after "Done" is tapped on the settings login. */
    private const val CONFIRM_WAIT_MS = 1_500L

    /** A site login from settings is open: the task's web handover waits for it to close. */
    val loginOpen: Boolean get() = _session.value?.loginMode == true
    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session.asStateFlow()

    /**
     * Task handover: opens the handover UI and moves the tab over. Returns false when a handover is already in progress, the tab does not belong to [taskId] or can no longer be used.
     * [currentKey] gives the task's wait id now: if it has already changed when a button is pressed (this wait has passed) nothing is done.
     */
    fun show(
        context: Context, tab: WebTab, home: WebHost, reason: String, message: String?, waitKey: Int, taskId: String,
        onAction: (Action) -> Unit = taskActions(context.applicationContext, waitKey, null),
        currentKey: (() -> Int?)? = null,
    ): Boolean {
        if (_session.value != null || tab.crashed || tab.destroyed || home.closed || tab.ownerTaskId != taskId) return false
        val guarded: (Action) -> Unit = { a ->
            val now = currentKey?.invoke()
            // "Cancel task" counts whichever wait it is
            if (a != Action.Cancel && currentKey != null && now != waitKey) android.util.Log.i("AiraWebHandover", "ignored $a for a past wait ($waitKey, now $now)")
            else onAction(a)
        }
        _session.value = Session(tab, home, reason, message, waitKey, guarded)
        context.startActivity(WebTakeoverPage.intent(context))
        return true
    }

    /** "Open login" on the settings page: opens a visible tab on the main screen, the user logs in themselves and taps "Done" to finish. Called on the main thread. */
    fun showLogin(context: Context, host: String, onDone: (String) -> Unit = { WebSites.registry(context).markLoggedIn(it) }): Boolean {
        if (_session.value != null) return false
        val url = "https://${host.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')}/"
        if (WebUrlPolicy.checkNavigable(url) != null) return false
        val tab = WebTab(context.applicationContext, "login", "settings")
        tab.view.loadUrl(url)
        _session.value = Session(tab, null, null, null, -1) { action ->
            if (action != Action.Done) {
                end()
                return@Session
            }
            // The button is pressed on the main thread: the user said done, and if the page is not seen to be still logged out it is recorded; the tab is closed after the read
            val fallback = (tab.view.url ?: _session.value?.url)?.let(WebUrlPolicy::host)
            val decided = java.util.concurrent.atomic.AtomicBoolean(false)
            fun finish(host: String?, state: LoginState) {
                if (!decided.compareAndSet(false, true)) return
                if (host != null && state != LoginState.SignedOut) onDone(host)
                end()
            }
            LoginProbe.probe(tab) { host, state -> finish(host, state) }
            main.postDelayed({ finish(fallback, LoginState.Unknown) }, CONFIRM_WAIT_MS)
        }
        context.startActivity(WebTakeoverPage.intent(context))
        return true
    }

    /**
     * Ends this handover: the UI closes and the view goes back to the background host (for login from settings the tab is destroyed). Returns the number of operations and the page title during the handover;
     * null when no handover is in progress. When [loggedIn] (the user handed it back) it takes a look at the page after the view is put back, and records it in [registry] only if it is seen to be logged in. Callable from any thread.
     */
    fun end(loggedIn: Boolean = false, registry: SiteRegistry? = null, tab: WebTab? = null): HandoverActivity? {
        val s = _session.value ?: return null
        // When [tab] is given only that tab's handover is ended (other tasks' are left alone when running in parallel); only one ends at a time
        if (tab != null && s.tab !== tab) return null
        if (!_session.compareAndSet(s, null)) return null
        main.post {
            restore(s)
            if (loggedIn && registry != null) LoginProbe.probe(s.tab) { host, state ->
                if (state == LoginState.SignedIn) registry.markLoggedIn(host)
                else android.util.Log.i("AiraWebHandover", "takeover on $host handed back; sign-in not confirmed ($state), not recorded")
            }
        }
        return HandoverActivity(s.inputs, s.title?.takeIf { it.isNotBlank() }, s.url?.takeIf { it.isNotBlank() })
    }

    /** The view goes back to the background host; with no host (login from settings) it is destroyed. */
    internal fun restore(s: Session) {
        if (s.tab.destroyed) return
        val home = s.home
        if (home == null) {
            s.tab.destroy()
            return
        }
        // The tab crashed or the host is already closed (the task has ended): do not hang it back, leave it for the tab pool to clean up
        if (s.tab.crashed || home.closed) {
            (s.tab.view.parent as? android.view.ViewGroup)?.removeView(s.tab.view)
            return
        }
        home.attach(s.tab)
    }

    /** Buttons of the task handover -> actions of the task service, carrying this wait's id and the task id (with several tasks running at once it acts only on this one). */
    fun taskActions(context: Context, waitKey: Int, runKey: String?): (Action) -> Unit = { action ->
        when (action) {
            Action.HandBack, Action.Done -> TaskService.handBack(context, waitKey, runKey)
            Action.FinishedMyself -> TaskService.finishedMyself(context, waitKey, runKey)
            Action.Cancel -> TaskService.cancel(context, runKey)
            Action.PutAside -> TaskService.putAside(context, waitKey, runKey)
        }
    }
}
