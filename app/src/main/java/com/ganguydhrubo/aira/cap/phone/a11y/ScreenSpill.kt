package com.ganguydhrubo.aira.cap.phone.a11y

import android.accounts.AccountManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.ganguydhrubo.aira.core.screen.uistate.LaunchChoice
import com.ganguydhrubo.aira.core.screen.uistate.LaunchChooser
import com.ganguydhrubo.aira.core.screen.uistate.OpenedElsewhere
import com.ganguydhrubo.aira.cap.phone.shell.MainScreenWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Everything about "app opened on the user's main screen": watches the main screen for tasks that pop up before and after an action, moves apps opened on the main screen back to Aira's display,
 * or waits for the user to finish choosing or handling on the main screen. Shares the fields and methods of [AndroidScreen] through the back-reference [screen].
 */
internal class ScreenSpill(private val screen: AndroidScreen) {

    /** Watch of one action: [since] when it started, [topBefore] the top task on the main screen then, [agentTopBefore] the top task on Aira's display then,
     * [userActiveBefore] the user had just acted on the main screen before the action started. */
    internal class Watch(val since: Long, val topBefore: Int, val agentTopBefore: Int, val userActiveBefore: Boolean)

    /** Apps moved back and the option recognised (when the system asks which one to open). */
    internal class Spill(val opened: OpenedElsewhere, val chooser: LaunchChoice?)

    /** Watch of the latest action; cleared after [AndroidScreen.SPILL_WINDOW_MS]. */
    @Volatile internal var watch: Watch? = null

    /** Up to which moment records were already judged: the same one is not judged twice. */
    @Volatile internal var consumed = 0L

    /** Tasks moved from the user's main screen back to Aira's display, and ones opened from within them: when on top they count as opened by the target app, not as switched away. */
    internal val adopted: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    internal val _userPick = MutableStateFlow<AndroidScreen.UserPick?>(null)
    /** Currently waiting for the user to choose on the main screen; the task stops accordingly and the capsule asks the user to choose. */
    internal val userPick: StateFlow<AndroidScreen.UserPick?> = _userPick.asStateFlow()

    /** What must be told to the model after the things waiting for the user are done, reported at the next read or action. */
    @Volatile internal var pendingReport: Spill? = null

    /** The moment and package of the user's taps on the main screen (recorded only in the short span before and after an action). */
    internal val userTaps = java.util.concurrent.ConcurrentLinkedDeque<MainScreenSpill.Tap>()

    /** The main-screen interaction count when the last action started; if the count changed between two actions the user acted on the main screen (a tap before the action has no available timestamp). */
    @Volatile internal var lastInteractions = -1L
    internal val spillScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile internal var tapWatch: Job? = null
    @Volatile internal var tapWatchUntil = 0L

    /** Navigation evidence of the user going back to the home screen; the launcher app is resolved by HOME, not hard-coded. */
    internal val homeApps: Set<String> by lazy {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        runCatching { screen.a11y.packageManager.queryIntentActivities(home, 0).map { it.activityInfo.packageName } }.getOrDefault(emptyList()).toSet()
    }

    /** Not counted as opened on the main screen: Aira itself, the launcher app. */
    internal val notSpills: Set<String> by lazy { homeApps + screen.a11y.packageName }

    /** Before an action: asks the built-in helper to watch the main screen and records the top task of both displays now; null (no watching) if there is no display, a handover is on, or the helper does not support it. */
    internal fun armSpillWatch(): Watch? {
        if (!screen.hasDisplay || screen.handedOver()) return null
        val count = ScreenAccessibility.mainInteractionCount()
        val userActiveBefore = lastInteractions >= 0 && count != lastInteractions
        lastInteractions = count
        val since = SystemClock.uptimeMillis()
        watchUserTaps(since + AndroidScreen.SPILL_WINDOW_MS)
        val top = runCatching { screen.shell.watchMainScreen(AndroidScreen.SPILL_WINDOW_MS.toInt()) }.getOrNull() ?: return null
        val agentTop = runCatching { screen.shell.topTaskId(screen.displayId) }.getOrDefault(-1)
        return Watch(since, top, agentTop, userActiveBefore).also { watch = it }
    }

    /** Records the user's taps on the main screen during the watch (Aira's own overlay does not count); stops by itself when it expires. */
    internal fun watchUserTaps(until: Long) {
        tapWatchUntil = maxOf(tapWatchUntil, until)
        if (tapWatch?.isActive == true) return
        tapWatch = spillScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val collecting = launch(start = CoroutineStart.UNDISPATCHED) {
                screen.a11y.eventsFor(Display.DEFAULT_DISPLAY).collect { e ->
                    val systemTouch = e.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START
                    if (MainScreenSpill.isUserTap(e.eventType) &&
                        // A click on Aira's overlay control itself is not the user opening another app; system touch events have no such package-name ambiguity
                        (systemTouch || e.packageName?.toString() != screen.a11y.packageName)
                    ) {
                        // System touch events carry the real time of occurrence; entries such as the notification shade and the launcher that send no control click events must not be missed either
                        val at = if (systemTouch) e.eventTime else SystemClock.uptimeMillis()
                        userTaps.addLast(MainScreenSpill.Tap(at, e.packageName?.toString()))
                        while (userTaps.size > AndroidScreen.MAX_USER_TAPS) userTaps.pollFirst()
                    }
                }
            }
            while (true) {
                val left = tapWatchUntil - SystemClock.uptimeMillis()
                if (left <= 0) break
                delay(left)
            }
            collecting.cancel()
        }
    }

    /**
     * After an action: asks the built-in helper which tasks popped up on the main screen since the action started, judges by [MainScreenSpill]; ones opened on the main screen are moved back to Aira's display,
     * ones opened inside an app the user is actively using are only reported, not moved. Null if none.
     */
    internal suspend fun takeSpill(w: Watch?): Spill? {
        if (w == null || screen.handedOver()) return null
        val b = runCatching { screen.shell.mainArrivals(maxOf(w.since, consumed + 1)) }.getOrNull() ?: return null
        val arrivals = parseArrivals(b)
        arrivals.maxOfOrNull { it.at }?.let { consumed = maxOf(consumed, it) }
        var last: Spill? = null
        for (v in MainScreenSpill.decide(arrivals, w.since, AndroidScreen.SPILL_WINDOW_MS, w.topBefore, notSpills, userTaps.toList(), homeApps, w.userActiveBefore)) {
            val a = v.arrival
            val pkg = a.packageName ?: continue
            // What opened on the user's main screen is not on the display the app access boundary looks at: disabled ones are not moved or read
            screen.appAccess.current().denial(pkg)?.let { throw it }
            last = when (v) {
                // Ones where the system asks which one to open are handled as a chooser first; popups the user must handle in person (login verification, account confirmation and the like) stay on the main screen and are not moved to Aira's display
                is MainScreenSpill.PullBack -> leaveForUser(a, pkg, w) ?: leavePopup(a, pkg) ?: pullBack(a, pkg) ?: last
                is MainScreenSpill.InUse -> Spill(OpenedElsewhere(pkg, screen.appLabel(pkg), pulledBack = false, inProfile = inProfileOf(pkg, a.userId)), null)
            }
        }
        if (last != null) Log.i(AndroidScreen.TAG, "opened on the main screen after an action: ${last.opened}")
        return last
    }

    /**
     * When the watch of the last action has not expired, ask once more (for something that opened a while after that action); if expired, clear it.
     * What is to be said after the user finished choosing or handling on the main screen comes first.
     */
    internal suspend fun lateSpill(): Spill? {
        pendingReport?.let { pendingReport = null; return it }
        val w = watch ?: return null
        val spill = takeSpill(w)
        if (SystemClock.uptimeMillis() > w.since + AndroidScreen.SPILL_WINDOW_MS) watch = null
        return spill
    }

    /**
     * What popped up on the main screen is a popup the user must handle in person (login verification, account confirmation, payment confirmation and the like): do not move it, leave it on the user's screen.
     * Criteria: a page of the system account sign-in service (a package that registered an account authenticator and has no launcher icon), the top window is not full screen (dialog, bottom sheet), the window has a password field, or the page itself stays out of recents (excludeFromRecents).
     * Moving such a window to Aira's display would make it vanish from in front of the user, who could then not tap confirm on the main screen. Null if not.
     * noHistory does not count: the splash page of many apps carries it, and counting it would treat ordinary apps as popups.
     */
    internal suspend fun leavePopup(a: MainScreenSpill.Arrival, pkg: String): Spill? =
        if (needsUserWindow(a, pkg)) popup(a, pkg) else null

    /** Whether the top window of this task on the main screen is a popup the user must handle in person (see [leavePopup]). Waits up to two more [AndroidScreen.POPUP_SETTLE_MS]. */
    internal suspend fun needsUserWindow(a: MainScreenSpill.Arrival, pkg: String): Boolean {
        if (isAuthenticatorUi(pkg)) return true
        val activity = a.topActivity?.let {
            runCatching { screen.a11y.packageManager.getActivityInfo(ComponentName(pkg, it), 0) }.getOrNull()
        }
        if (activity != null && activity.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0) return true
        val metrics = screen.a11y.resources.displayMetrics
        // A window that just appeared may still be in its opening animation (drawn smaller than full screen): wait until it settles and look again, so an ordinary app is not taken for a popup
        var window = topWindowOf(pkg)
        if (window == null) {
            delay(AndroidScreen.POPUP_SETTLE_MS)
            window = topWindowOf(pkg) ?: return false
        }
        if (isNarrow(window, metrics)) {
            delay(AndroidScreen.POPUP_SETTLE_MS)
            val settled = topWindowOf(pkg) ?: return false
            if (isNarrow(settled, metrics)) return true
            window = settled
        }
        return ScreenReader.read(listOf(window), metrics.widthPixels, metrics.heightPixels).passwordField
    }

    internal fun topWindowOf(pkg: String): AccessibilityWindowInfo? =
        ScreenReader.contentWindows(screen.a11y.windowsOn(Display.DEFAULT_DISPLAY)).firstOrNull { it.root?.packageName?.toString() == pkg }

    /**
     * Whether this package is the system's account sign-in service: it registered an account authenticator (AccountManager.authenticatorTypes, platform data) and has no launcher icon itself
     * (no LAUNCHER entry). Such a package has no home page of its own, and what pops up from it on the main screen is only add-account, sign-in, verification or code pages, which are the user's business,
     * so even full screen and without a password field it must not be moved to Aira's display. Authenticator packages with a launcher icon (chat apps that sync contacts, mail apps and the like) do not count,
     * their conversation, share and compose pages are moved back as usual. The authenticator table is read fresh each time: newly installed authenticators are recognised too, and this step runs only when a page popped up on the main screen.
     */
    internal fun isAuthenticatorUi(pkg: String): Boolean {
        val authenticators = runCatching { AccountManager.get(screen.a11y).authenticatorTypes.mapNotNull { it.packageName }.toSet() }
            .getOrDefault(emptySet())
        if (pkg !in authenticators) return false
        // A package with a launcher icon is always visible to Aira (checked through LAUNCHER in the manifest); only when it cannot be found does it count as having none
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        val hasLauncher = runCatching { screen.a11y.packageManager.queryIntentActivities(launcher, 0).isNotEmpty() }.getOrDefault(true)
        return MainScreenSpill.authenticatorUi(pkg, authenticators, hasLauncher)
    }

    /** The window does not cover the whole screen: dialog, bottom sheet, floating window and the like. */
    internal fun isNarrow(window: AccessibilityWindowInfo, metrics: android.util.DisplayMetrics): Boolean {
        val bounds = Rect()
        window.getBoundsInScreen(bounds)
        return bounds.width() < metrics.widthPixels * AndroidScreen.FULL_SCREEN_SHARE || bounds.height() < metrics.heightPixels * AndroidScreen.FULL_SCREEN_SHARE
    }

    internal suspend fun popup(a: MainScreenSpill.Arrival, pkg: String): Spill =
        Spill(OpenedElsewhere(pkg, screen.appLabel(pkg), pulledBack = false, inProfile = inProfileOf(pkg, a.userId), needsUser = true), null)

    /**
     * What opened on the main screen is the window where the system asks "which one to open with" (the system chooser, or an option in a system package's window matching an app installed twice;
     * the chooser of each system is not necessarily the stock one): do not move it, leave it for the user to choose on their own screen, and record it so the task waits. Null if not.
     */
    internal suspend fun leaveForUser(a: MainScreenSpill.Arrival, pkg: String, w: Watch): Spill? {
        val system = screen.isSystemPackage(pkg)
        val choice = if (system) mainChooser(pkg) else null
        if (MainScreenSpill.handling(system, pkg in screen.systemPickers, choice != null) != MainScreenSpill.Handling.LeaveForUser) return null
        val app = choice?.options?.firstOrNull()?.label ?: screen.appLabel(pkg)
        _userPick.value = AndroidScreen.UserPick(a.taskId, pkg, app, w.topBefore, w.agentTopBefore, a.at)
        return Spill(OpenedElsewhere(pkg, app, pulledBack = false, picker = true), choice)
    }

    /** Moves the task opened on the main screen to Aira's display (only moves, does not reopen it for it) and waits for it to reach the top; null if it cannot be moved. */
    internal suspend fun pullBack(a: MainScreenSpill.Arrival, pkg: String, byUser: Boolean = false): Spill? {
        if (!runCatching { screen.shell.moveTask(a.taskId, screen.displayId) }.getOrDefault(false)) {
            Log.w(AndroidScreen.TAG, "could not move task ${a.taskId} ($pkg) from the main screen")
            return null
        }
        adopted += a.taskId
        // Not known in advance which app will open: claim after moving it back; if the claim fails do not undo
        if (screen.checkOtherTasks) screen.reserve(pkg)
        val deadline = SystemClock.uptimeMillis() + AndroidScreen.LAUNCH_WAIT_MS
        while (runCatching { screen.shell.topTaskId(screen.displayId) }.getOrDefault(-1) != a.taskId && SystemClock.uptimeMillis() < deadline) delay(AndroidScreen.POLL_MS)
        screen.waitStable(AndroidScreen.SETTLE_CAP_MS)
        val profile = if (screen.isSystemPackage(pkg)) null else inProfileOf(pkg, a.userId)
        return Spill(OpenedElsewhere(pkg, screen.appLabel(pkg), pulledBack = true, inProfile = profile, byUser = byUser), null)
    }

    /**
     * Whether this system package's window on the main screen is asking which one to open: it is not known in advance which app it asks for, so the names of apps installed twice are matched against the options in the window
     * (an app installed twice is exactly the case where it asks this); reads only this system window, null if nothing matches.
     */
    internal suspend fun mainChooser(pkg: String): LaunchChoice? {
        val w = ScreenReader.contentWindows(screen.a11y.windowsOn(Display.DEFAULT_DISPLAY)).firstOrNull { it.root?.packageName?.toString() == pkg } ?: return null
        val elements = ScreenReader.read(listOf(w), screen.display.width, screen.display.height).entries.map { it.element }
        for ((app, names) in screen.otherProfiles()) {
            val label = screen.appLabel(app) ?: continue
            LaunchChooser.options(label, elements, names)?.let { return LaunchChoice(pkg, it) }
        }
        return null
    }

    /**
     * Called before the next screen-changing action of a task: waits for the user to finish choosing on the main screen (watching the main screen until then). After the choice, ordinary pages opened on the main screen are moved back to Aira's display
     * (moved only; the opener is still the original app); ones needing the user's own handling (password needed, window unreadable, like payment or fingerprint) stay on the main screen and return [AndroidScreen.PickResult.NeedsUser];
     * ones opened on Aira's display are counted too; if the user dismissed the question, say so truthfully. Null when not waiting.
     */
    suspend fun awaitUserPick(): AndroidScreen.PickResult? = withContext(Dispatchers.IO) {
        val p = _userPick.value ?: return@withContext null
        try {
            while (runCatching { screen.shell.displayOfTask(p.taskId) }.getOrDefault(-1) == Display.DEFAULT_DISPLAY) {
                runCatching { screen.shell.watchMainScreen(AndroidScreen.SPILL_WINDOW_MS.toInt()) }
                delay(AndroidScreen.PICK_POLL_MS)
            }
            val gone = SystemClock.uptimeMillis()
            runCatching { screen.shell.watchMainScreen(AndroidScreen.SPILL_WINDOW_MS.toInt()) }
            val deadline = gone + AndroidScreen.PICK_WAIT_MS
            while (true) {
                val arrivals = runCatching { screen.shell.mainArrivals(p.since) }.getOrNull()?.let(::parseArrivals).orEmpty()
                val opened = MainScreenSpill.picked(arrivals, p.taskId, gone, AndroidScreen.PICK_SLACK_MS, AndroidScreen.PICK_WAIT_MS, p.topBefore, notSpills, homeApps)
                arrivals.maxOfOrNull { it.at }?.let { consumed = maxOf(consumed, it) }
                if (opened != null) {
                    val pkg = opened.packageName!!
                    if (needsUser(pkg) || needsUserWindow(opened, pkg)) {
                        return@withContext AndroidScreen.PickResult.NeedsUser(opened.taskId, pkg, screen.appLabel(pkg) ?: p.app, opened.userId)
                    }
                    pendingReport = pullBack(opened, pkg)
                    return@withContext AndroidScreen.PickResult.Settled
                }
                // The chosen app opened on Aira's display (opened from there)
                val top = runCatching { screen.shell.topTaskId(screen.displayId) }.getOrDefault(-1)
                if (top >= 0 && top != p.agentTop && top !in adopted) {
                    adopted += top
                    screen.waitStable(AndroidScreen.SETTLE_CAP_MS)
                    val pkg = runCatching { screen.shell.packageOfTask(top) }.getOrNull() ?: p.packageName
                    val profile = inProfileOf(pkg, runCatching { screen.shell.userOfTask(top) }.getOrDefault(-1))
                    pendingReport = Spill(OpenedElsewhere(pkg, screen.appLabel(pkg), pulledBack = true, inProfile = profile), null)
                    return@withContext AndroidScreen.PickResult.Settled
                }
                if (SystemClock.uptimeMillis() >= deadline) break
                delay(AndroidScreen.POLL_MS)
            }
            pendingReport = Spill(OpenedElsewhere(p.packageName, p.app, pulledBack = false, picker = true, closed = true), null)
            AndroidScreen.PickResult.Settled
        } finally {
            _userPick.value = null
        }
    }

    /** After the user finished ([AndroidScreen.PickResult.NeedsUser]) and tapped continue: if it is still on the main screen move it back to Aira's display and carry on; if it has closed, say so truthfully. */
    suspend fun afterUserStep(r: AndroidScreen.PickResult.NeedsUser) = withContext(Dispatchers.IO) {
        val still = runCatching { screen.shell.displayOfTask(r.taskId) }.getOrDefault(-1) == Display.DEFAULT_DISPLAY
        val moved = if (still) pullBack(MainScreenSpill.Arrival(r.taskId, r.packageName, r.userId, 0, Display.DEFAULT_DISPLAY, false, true, Display.DEFAULT_DISPLAY), r.packageName, byUser = true) else null
        pendingReport = moved ?: Spill(OpenedElsewhere(r.packageName, r.app, pulledBack = false, byUser = true), null)
    }

    /**
     * This app's window on the main screen needs the user's own handling: it has a password field, or when the tree yields nothing and the main screen is captured the system reports a screenshot-protected window (the captured picture is not kept and is dropped at once).
     * Only checks whether it exists, does not read what is written in it.
     */
    internal suspend fun needsUser(pkg: String): Boolean {
        // What is read is a window on the user's main screen, which the app access boundary cannot see: disabled ones are not read
        screen.appAccess.current().denial(pkg)?.let { throw it }
        // A window that just came up takes a moment to be readable: conclude once content is readable (or a password field is seen); if still unreadable at the time limit, check whether it is screenshot-protected
        val deadline = SystemClock.uptimeMillis() + AndroidScreen.PICK_READ_MS
        while (true) {
            val mine = ScreenReader.contentWindows(screen.a11y.windowsOn(Display.DEFAULT_DISPLAY)).filter { it.root?.packageName?.toString() == pkg }
            val r = mine.takeIf { it.isNotEmpty() }?.let { ScreenReader.read(it, screen.display.width, screen.display.height) }
            val readable = r?.entries?.any { it.element.meaningful } == true
            if (r?.passwordField == true || readable) return MainScreenSpill.needsUser(r?.passwordField == true, readable, secureWindow = false)
            if (SystemClock.uptimeMillis() >= deadline) {
                val shot = runCatching { screen.a11y.takeMainScreenshot() }.getOrNull()
                (shot as? ScreenAccessibility.MainShot.Ok)?.bitmap?.recycle()
                return MainScreenSpill.needsUser(passwordField = false, readable = false, secureWindow = shot is ScreenAccessibility.MainShot.Secure)
            }
            delay(AndroidScreen.POLL_MS * 2)
        }
    }

    /**
     * Before the action the top on Aira's display was a moved-back task (or one opened from it), and after the action the top became another task:
     * this one was also opened along that route, count it in too. For an app installed twice, report which copy was opened.
     */
    internal suspend fun adoptFromAdopted(w: Watch?): String? {
        if (w == null || w.agentTopBefore !in adopted) return null
        val top = runCatching { screen.shell.topTaskId(screen.displayId) }.getOrDefault(-1)
        if (top < 0 || top == w.agentTopBefore || top in adopted || top == screen._target.value?.taskId) return null
        adopted += top
        val pkg = runCatching { screen.shell.packageOfTask(top) }.getOrNull() ?: return null
        return inProfileOf(pkg, runCatching { screen.shell.userOfTask(top) }.getOrDefault(-1))
    }

    /** Which copy an app installed twice opened: the one in the same user as Aira is the original copy; null if only one copy is installed or it cannot be told. */
    internal suspend fun inProfileOf(pkg: String, userId: Int): String? {
        if (userId < 0 || pkg !in screen.otherProfiles()) return null
        return if (userId == AndroidScreen.myUser) OpenedElsewhere.MAIN_PROFILE else OpenedElsewhere.OTHER_PROFILE
    }

    internal fun parseArrivals(b: Bundle): List<MainScreenSpill.Arrival> {
        val tasks = b.getIntArray(MainScreenWatch.KEY_TASK) ?: return emptyList()
        val packages = b.getStringArray(MainScreenWatch.KEY_PACKAGE)
        val users = b.getIntArray(MainScreenWatch.KEY_USER)
        val at = b.getLongArray(MainScreenWatch.KEY_AT)
        val from = b.getIntArray(MainScreenWatch.KEY_FROM)
        val same = b.getBooleanArray(MainScreenWatch.KEY_SAME_TASK)
        val standard = b.getBooleanArray(MainScreenWatch.KEY_STANDARD)
        val activity = b.getStringArray(MainScreenWatch.KEY_ACTIVITY)
        val now = b.getIntArray(MainScreenWatch.KEY_NOW)
        if (packages == null || users == null || at == null || from == null || same == null || standard == null || now == null) return emptyList()
        return tasks.indices.map { i ->
            MainScreenSpill.Arrival(tasks[i], packages[i], users[i], at[i], from[i], same[i], standard[i], now[i], activity?.getOrNull(i))
        }
    }

    internal fun hintLateSpill(o: OpenedElsewhere): String {
        val name = "${o.app ?: o.packageName} (${o.packageName})"
        val copy = when (o.inProfile) {
            OpenedElsewhere.OTHER_PROFILE -> " It is the other copy of the app (clone or other profile): if the user did not ask for that copy, go back and pick the other option."
            OpenedElsewhere.MAIN_PROFILE -> " It is the main copy of the app."
            else -> ""
        }
        return when {
            o.closed -> "The user closed the system's question on their screen without picking, so nothing was opened. Decide what to do next; do not simply repeat the action."
            o.byUser && !o.pulledBack -> "$name needed the user; they handled it on their own screen and tapped continue, and it has closed. Observe before acting."
            o.byUser -> "$name needed the user; they handled it on their own screen and tapped continue. It is now in front on Aira's screen. Observe before acting."
            o.needsUser && o.onUserScreen -> "It was $name: a popup on the user's screen that needs them (a sign-in, verification or confirmation step). " +
                "It was left there on purpose; do not repeat the action. Call hand_to_user so they can finish it, then observe before acting."
            o.pulledBack -> "It was $name, now in front on Aira's screen.$copy Observe before acting."
            else -> "It was $name, which the user is using on their own screen, so it was left there. " +
                "Do not repeat the previous action: call hand_to_user with reason other so the user can do that step there, or wait and try again later."
        }
    }
}
