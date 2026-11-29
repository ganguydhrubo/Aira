package com.ganguydhrubo.aira.cap.phone.a11y

import android.accounts.AccountManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ganguydhrubo.aira.core.cap.phone.GesturePacing
import com.ganguydhrubo.aira.core.cap.phone.TypingPacing
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.media.ShareableFile
import com.ganguydhrubo.aira.core.screen.uistate.APP_IN_USE_BY_OTHER_TASK
import com.ganguydhrubo.aira.core.screen.uistate.AppWait
import com.ganguydhrubo.aira.core.screen.uistate.AppCopy
import com.ganguydhrubo.aira.core.screen.uistate.AppProfiles
import com.ganguydhrubo.aira.core.screen.uistate.LaunchChoice
import com.ganguydhrubo.aira.core.screen.uistate.LaunchChooser
import com.ganguydhrubo.aira.core.screen.uistate.OpenedElsewhere
import com.ganguydhrubo.aira.core.screen.uistate.UnseenField
import com.ganguydhrubo.aira.core.screen.uistate.normalize
import com.ganguydhrubo.aira.core.screen.uistate.Relocation
import com.ganguydhrubo.aira.core.screen.uistate.ScreenCheck
import com.ganguydhrubo.aira.core.screen.uistate.ScreenDiagnosis
import com.ganguydhrubo.aira.core.screen.uistate.ScreenFacts
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.screen.uistate.ScreenEvent
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.VisibleTextLine
import com.ganguydhrubo.aira.core.screen.uistate.SystemCommandResult
import com.ganguydhrubo.aira.core.screen.uistate.SystemAction
import com.ganguydhrubo.aira.core.screen.uistate.SystemActionResult
import com.ganguydhrubo.aira.core.screen.uistate.WheelOutcome
import com.ganguydhrubo.aira.cap.phone.shell.AsciiTextKeys
import com.ganguydhrubo.aira.cap.phone.shell.SystemIntents
import com.ganguydhrubo.aira.core.screen.visual.FrameGrid
import com.ganguydhrubo.aira.core.screen.uistate.Verification
import com.ganguydhrubo.aira.core.screen.uistate.TextField
import com.ganguydhrubo.aira.core.screen.uistate.typeAndVerify
import com.ganguydhrubo.aira.core.screen.uistate.relocate
import com.ganguydhrubo.aira.core.screen.uistate.RELOCATE_MAX_SHIFT
import com.ganguydhrubo.aira.core.screen.uistate.BackAffordance
import com.ganguydhrubo.aira.cap.phone.display.FrameMath
import com.ganguydhrubo.aira.cap.phone.display.LazyAgentDisplay
import com.ganguydhrubo.aira.shell.IAiraShell
import com.ganguydhrubo.aira.cap.phone.shell.MainScreenWatch
import com.ganguydhrubo.aira.cap.phone.shell.ShellService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Android implementation of [ScreenPort]: reads the accessibility windows of the agent's virtual display and acts on it.
 * After every action it waits for the UI to settle, checks it took effect using the control-tree fingerprint (plus the picture), and checks that another app did not take the foreground.
 * The virtual display is only built on first use (first launch_app, or a system command or event tool): until then reading gives an empty screen and other actions fail with [NO_APP_OPEN]; they never build the display themselves.
 * A built display does not mean an app was opened: for a task that only ran system commands the display is empty.
 */
class AndroidScreen(
    internal val a11y: ScreenAccessibility,
    internal val shell: IAiraShell,
    internal val display: LazyAgentDisplay,
    /** True while the clipboard is temporarily replaced with Aira's text, false after restore; the task service records it so the next start can restore after an unexpected process death. */
    internal val clipHeld: (Boolean) -> Unit = {},
    /** The clipboard is global: when several tasks run at once, the paste fallback shares one lock. */
    internal val clipLock: Lock = ReentrantLock(),
    /** True for parallel tasks: before opening an app, check whether it is being used by another task on another Aira display. */
    internal val checkOtherTasks: Boolean = false,
    /** For parallel tasks, claims this package for this task; returns false if another task already holds it (and is still using it). */
    internal val reserve: (String) -> Boolean = { true },
    /** Same as [reserve], but for the copy installed in another user (user id): claimed separately from the original copy so two tasks can each use one copy. */
    internal val reserveCopy: (String, Int) -> Boolean = { _, _ -> true },
    /** After a successful clipboard swap, hands over the user's original text and the text Aira put in, for encrypted backup (restored from it after a process kill). */
    internal val clipSaved: (original: String, ours: String) -> Unit = { _, _ -> },
    /** The app is currently in the user's hands (handover): whatever opens on the main screen then is the user's business, do not move it. */
    internal val handedOver: () -> Boolean = { false },
    /** Gesture pacing: pause before touch-down, hold time, landing offset, swipe arc and speed (see [GesturePacing]). */
    internal val pacing: GesturePacing = GesturePacing.human(),
    /** Typing pacing inside the app with this package name (see [TypingPacing]); by default the whole text is written at once. */
    internal val typing: (String?) -> TypingPacing = { TypingPacing.Instant },
    /** Before the launch is sent: [packageName] is about to open (the copy in user [user]; null for the original copy). The task service mutes first so there is no sound at the start. */
    internal val beforeOpen: (packageName: String, user: Int?) -> Unit = { _, _ -> },
    /** Launch was refused or nothing opened: undo what [beforeOpen] did in advance. */
    internal val notOpened: (packageName: String, user: Int?) -> Unit = { _, _ -> },
    override val appAccess: com.ganguydhrubo.aira.core.device.access.AppAccessPolicy = com.ganguydhrubo.aira.core.device.access.AppAccessPolicy.ALLOW,
    /** Turns an audio file in the workspace into a shareable content URI; when empty, this display does not support audio sharing. */
    internal val shareAudioFile: (suspend (path: String) -> ShareableFile?)? = null,
    /** Turns an image file in the workspace into a shareable content URI; when empty, this display does not support image sharing. */
    internal val shareImageFile: (suspend (path: String) -> ShareableFile?)? = null,
    /** Turns a video file in the workspace into a shareable content URI; when empty, this display does not support video sharing. */
    internal val shareVideoFile: (suspend (path: String) -> ShareableFile?)? = null,
    /** For parallel tasks: by claim registry, whether this task can claim this package now ([user] copy; null for the original copy). Only checks, does not claim. */
    internal val appFree: (packageName: String, user: Int?) -> Boolean = { _, _ -> true },
    /**
     * For parallel tasks: waits for other tasks to release this package, at most that long; [free] is the full check (not on another display, and nobody holds it in the registry).
     * The task service uses this to register "who waits for whom" and detect mutual waits; while waiting the UI says "waiting for another task to finish with an app".
     */
    internal val awaitApp: suspend (packageName: String, user: Int?, timeoutMs: Long, free: suspend () -> Boolean) -> AppWait =
        { _, _, _, _ -> AppWait.Unsupported },
) : ScreenPort {
    /** -1 while the display is not built; only use after confirming the display is built. */
    internal val displayId get() = display.current?.displayId ?: -1
    /** The display is built (does not mean an app was opened). */
    internal val hasDisplay get() = display.current != null
    internal val screenWidth get() = display.current?.width ?: display.width
    internal val screenHeight get() = display.current?.height ?: display.height
    internal val ids = NodeIds()

    /** Package of the last successful launch_app, used to tell whether we were switched away. */
    @Volatile internal var targetPackage: String? = null

    /** Package whose window asked "which one to open" at the last app open: it being in the foreground does not count as switched away. */
    @Volatile internal var chooserPackage: String? = null

    /**
     * The app the agent is using and its task id (-1 if it is not on top when opened); the task service uses it to mute and watch whether it gets moved away.
     * [userId] is the user the task belongs to (tells which copy when two are installed); -1 if unreadable.
     */
    data class TargetApp(val packageName: String, val taskId: Int, val userId: Int = -1)

    internal val _target = MutableStateFlow<TargetApp?>(null)
    val target: StateFlow<TargetApp?> = _target.asStateFlow()

    internal val systemPickers: Set<String> by lazy { SystemPickers.resolve(a11y.packageManager) }

    /** Package of system settings (resolved from Settings.ACTION_SETTINGS): a settings page opened in the target app's own task does not count as switched away. */
    internal val settingsPackage: String? by lazy { SystemPickers.settingsPackage(a11y.packageManager) }

    // ---------- Reading / screenshots / events ----------

    /** Sub-object for reading / screenshots / events, see [ScreenCapture]. */
    internal val capture = ScreenCapture(this)

    internal fun windows() = capture.windows()
    internal fun read() = capture.read()
    internal fun treeHash() = capture.treeHash()

    suspend fun accessPackages(): List<String?> = capture.accessPackages()
    suspend fun ensureDisplay() { capture.ensureDisplay() }

    override suspend fun snapshot(): ScreenSnapshot = capture.snapshot()
    override suspend fun peek(): ScreenSnapshot = capture.peek()
    internal suspend fun smsSnapshot(register: Boolean): ScreenSnapshot = capture.smsSnapshot(register)
    internal fun foregroundTaskPackage(): String? = capture.foregroundTaskPackage()
    fun foregroundApps(): Flow<TargetApp> = capture.foregroundApps()
    override suspend fun screenshotPng(): ByteArray? = capture.screenshotPng()
    internal fun frameServable(): Boolean = capture.frameServable()
    internal suspend fun awaitFrameAfter(startedAt: Long) = capture.awaitFrameAfter(startedAt)
    override suspend fun readVisibleText(): List<VisibleTextLine>? = capture.readVisibleText()
    override suspend fun frameGrid(): FrameGrid? = capture.frameGrid()
    override suspend fun checkScreen(): ScreenCheck = capture.checkScreen()
    override suspend fun waitStable(timeoutMs: Long): Boolean = capture.waitStable(timeoutMs)
    override suspend fun awaitChange(timeoutMs: Long): Boolean = capture.awaitChange(timeoutMs)
    override suspend fun waitFor(condition: String, value: String?, timeoutMs: Long): Boolean = capture.waitFor(condition, value, timeoutMs)
    internal fun containsText(node: com.ganguydhrubo.aira.core.screen.uistate.UiTreeNode, text: String): Boolean = capture.containsText(node, text)
    override suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? = capture.nextEvent(kind, packageName, timeoutMs)
    override suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> = capture.watchEvents(kind, packageName, durationMs, maxEvents)


    /** Monotonic clock time (nanoseconds) when the latest launch started, compared with the virtual display producer's frame timestamps. */
    @Volatile internal var frameGuardSince: Long? = null


    // ---------- Actions ----------

    /** Actions such as tap / swipe / scroll / back, see [ScreenActions]. */
    internal val actions = ScreenActions(this)

    override suspend fun systemCommand(command: String): SystemCommandResult? = actions.systemCommand(command)
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = actions.tapRef(ref, snapshotId)
    override suspend fun tapXY(x: Int, y: Int): ActionResult = actions.tapXY(x, y)
    override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = actions.doubleTapRef(ref, snapshotId)
    override suspend fun doubleTapXY(x: Int, y: Int): ActionResult = actions.doubleTapXY(x, y)
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = actions.swipe(x1, y1, x2, y2, durationMs)
    override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult = actions.gesture(paths, durationMs)
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult = actions.scroll(ref, snapshotId, down)
    override suspend fun idleScroll(fraction: Double): Boolean = actions.idleScroll(fraction)
    override suspend fun back(): ActionResult = actions.back()
    override suspend fun pressKey(keyCode: Int): ActionResult = actions.pressKey(keyCode)


    /** Type / paste / clear, see [TextInput]. */
    internal val textInput = TextInput(this)

    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult = textInput.typeText(ref, snapshotId, text)

    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult = textInput.clearText(ref, snapshotId)

    override suspend fun typeAt(x: Int, y: Int, text: String): ActionResult = textInput.typeAt(x, y, text)

    override suspend fun clearAt(x: Int, y: Int): ActionResult = textInput.clearAt(x, y)

    fun keyboardUp(): Boolean = textInput.keyboardUp()


    /** SMS login, see [SmsLogin]. */
    internal val smsLogin = SmsLogin(this)

    suspend fun prepareSmsLogin(p: com.ganguydhrubo.aira.core.cap.phone.sms.SmsLoginProfile, authorize: (() -> Boolean) -> Boolean): Boolean = smsLogin.prepareSmsLogin(p, authorize)
    suspend fun submitSmsLogin(p: com.ganguydhrubo.aira.core.cap.phone.sms.SmsLoginProfile, code: CharArray, authorize: (() -> Boolean) -> Boolean): Boolean = smsLogin.submitSmsLogin(p, code, authorize)
    suspend fun smsLoginOutcome(p: com.ganguydhrubo.aira.core.cap.phone.sms.SmsLoginProfile, code: CharArray): com.ganguydhrubo.aira.core.cap.phone.sms.SmsLoginOutcome = smsLogin.smsLoginOutcome(p, code)
    suspend fun fillSmsLoginCode(p: com.ganguydhrubo.aira.core.cap.phone.sms.SmsLoginProfile, code: CharArray, authorize: (() -> Boolean) -> Boolean): Boolean = smsLogin.fillSmsLoginCode(p, code, authorize)
    suspend fun requestSmsLoginCode(p: com.ganguydhrubo.aira.core.cap.phone.sms.SmsLoginProfile, authorize: (() -> Boolean) -> Boolean): Boolean = smsLogin.requestSmsLoginCode(p, authorize)


    /**
     * Launches onto the virtual display; with [cold], first ends the process to return to the app's initial page. If the user is using this app on the main screen it neither launches nor ends it,
     * retries after a short wait, and if still blocked leaves it to the agent to pause or ask the user to take over. The virtual display is built here on first use.
     */
    // ---------- Open / share / links ----------

    /** Open app / share / link, see [AppOpening]. */
    internal val opening = AppOpening(this)

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = opening.openApp(packageName, cold)
    override suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean): ActionResult = opening.openAppCopy(packageName, userId, cold)
    override suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait = opening.awaitAppFree(packageName, userId, timeoutMs)
    override suspend fun shareText(packageName: String, text: String): ActionResult = opening.shareText(packageName, text)
    override suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult = opening.shareAudio(packageName, path, text)
    override val canShareAudio: Boolean get() = opening.canShareAudio
    override suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult = opening.shareImage(packageName, path, text)
    override val canShareImage: Boolean get() = opening.canShareImage
    override suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult = opening.shareVideo(packageName, path, text)
    override val canShareVideo: Boolean get() = opening.canShareVideo
    suspend fun openOwnPage(intent: Intent): ActionResult = opening.openOwnPage(intent)

    /**
     * Opens a link or settings page. Like [openApp], builds the display on first use; does not open if the user is using that app on the main screen.
     * A settings page is expected to land in the system settings package, or in the given app if one is specified; landing elsewhere (system chooser, redirect page) still succeeds, with a note.
     */
    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult = withContext(Dispatchers.IO) {
        // If an app is specified, the app access boundary has already checked it; if not, with a non-empty list pick one that is not disabled here to take over
        val pinned = packageName ?: allowedLinkHandler(action, uri)
        val id = display.get().displayId
        val expected = pinned ?: settingsPackage.takeIf { action != null }
        if (checkOtherTasks && expected != null && !reserve(expected)) return@withContext IN_USE_BY_OTHER
        val before = ScreenReader.topPackage(windows())
        val beforeTree = treeHash()
        val startedAt = System.nanoTime()
        // Known in advance who opens it (app specified, settings page, link handled by only one app): mute before launch
        val early = expected ?: linkHandler(action, uri)
        early?.let { beforeOpen(it, null) }
        val code = shell.startView(id, action, uri, pinned)
        if (code != ShellService.START_OK) early?.let { notOpened(it, null) }
        when (code) {
            ShellService.START_OK -> Unit
            ShellService.START_IN_USE_ON_MAIN -> return@withContext ActionResult.Failed("app_in_use_by_user")
            ShellService.START_IN_USE_BY_OTHER -> return@withContext IN_USE_BY_OTHER
            ShellService.START_UNRESOLVED -> return@withContext ActionResult.Failed("link_unresolved")
            ShellService.START_INVALID_LINK -> return@withContext ActionResult.Failed("invalid_link")
            else -> return@withContext ActionResult.Failed("launch_failed")
        }
        // The link may land in another app, the system chooser or a new page of the same app; still the pre-launch frame must not be handed out.
        frameGuardSince = startedAt
        fun landed(): Boolean {
            val top = ScreenReader.topPackage(windows())
            return if (expected != null) top == expected else top != null && (top != before || treeHash() != beforeTree)
        }
        val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        while (!landed() && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        waitStable(SETTLE_CAP_MS)
        val top = ScreenReader.topPackage(windows())
        val changed = top != before || treeHash() != beforeTree
        if (changed) awaitFrameAfter(startedAt) else frameGuardSince = null
        // Only count the app that really opened the link: landing in the system chooser or elsewhere is not treated as the target
        val opened = top?.takeIf { if (expected != null) it == expected else it !in systemPickers }
        if (opened != null) {
            // For a link whose opener is not known in advance, claim after it lands; if the claim fails do not undo (the shell side already checked other displays)
            if (checkOtherTasks) reserve(opened)
            targetPackage = opened
            requestedUser = null
            val task = shell.topTaskId(displayId)
            _target.value = TargetApp(opened, task, userOf(task))
        }
        ok(hint = if (expected != null && top != expected) hintLinkElsewhere(top, expected) else null)
    }

    /**
     * Who opens a link with no app specified when the disabled list is non-empty: the system default if not disabled, otherwise the first non-disabled one; if all that can handle it are disabled, refuse.
     * Null when the list is empty or no app can handle it (hand to the system as usual, no extra check).
     */
    internal fun allowedLinkHandler(action: String?, uri: String?): String? {
        val access = appAccess.current()
        if (access.blocked.isEmpty()) return null
        val intent = Intent(action ?: Intent.ACTION_VIEW).apply {
            uri?.let { data = android.net.Uri.parse(it) }
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        val pm = a11y.packageManager
        val candidates = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.distinct() }
            .getOrDefault(emptyList())
        if (candidates.isEmpty()) return null
        val allowed = candidates.filter { access.denial(it) == null }
        if (allowed.isEmpty()) access.denial(candidates.first())?.let { throw it }
        val default = runCatching { pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull()
        return default?.takeIf { it in allowed } ?: allowed.first()
    }

    /** Who opens a link with no app specified: the one the system decides directly; null if the user must choose (lands in the system chooser) or it cannot be read. */
    internal fun linkHandler(action: String?, uri: String?): String? = runCatching {
        if (action != null || uri == null) return null
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE)
        a11y.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()?.takeIf { it !in systemPickers }

    internal fun hintLinkElsewhere(top: String?, expected: String) =
        "The link opened, but the screen shows ${top ?: "no app yet"} instead of $expected: a system chooser or a redirect page may have taken it. Observe before acting."

    /**
     * After a task is moved back onto this display, waits for its window to appear in the accessibility window list before the agent reads the screen;
     * otherwise the observe that follows may read an empty screen. Returns even if it never shows; the agent reads the screen and judges.
     */
    suspend fun awaitContent(): Boolean = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext false
        val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
        while (ScreenReader.topPackage(windows()) == null && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        waitStable(SETTLE_CAP_MS)
        ScreenReader.topPackage(windows()) != null
    }

    override suspend fun listApps(): List<Pair<String, String>> = withContext(Dispatchers.IO) { launchableApps(a11y.packageManager, a11y.packageName) }

    // ---------- System actions ----------

    /**
     * Performs system actions through standard Android intents (see [SystemIntents]). First checks on the Aira side who can handle it (capability detection, no display needed): none gives not_supported;
     * if several, [SystemIntents.choose] picks one directly. Then hands it to the built-in helper to launch onto Aira's display (built on first use), watching the main screen before and after as usual.
     * Alarms and timers should be set quietly: afterwards read the system's next alarm to verify; if the app opened its UI, report that truthfully. Alarm lists and new events wait for that app to be on top.
     */
    override suspend fun systemAction(action: SystemAction): SystemActionResult = withContext(Dispatchers.IO) {
        val intent = SystemIntents.toIntent(SystemIntents.spec(action))
        val pm = a11y.packageManager
        val handlers = runCatching {
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map {
                SystemIntents.Handler(it.activityInfo.packageName, it.activityInfo.name, (it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
            }
        }.getOrDefault(emptyList())
        val default = runCatching { pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull()
        // Only this place knows who handles it: skip disabled ones; refuse if all that can handle it are disabled
        val access = appAccess.current()
        val allowedHandlers = if (access.blocked.isEmpty()) handlers else handlers.filter { access.denial(it.packageName) == null }
        if (handlers.isNotEmpty() && allowedHandlers.isEmpty()) access.denial(handlers.first().packageName)?.let { throw it }
        val handler = SystemIntents.choose(allowedHandlers, default)
            ?: return@withContext SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
        val pkg = handler.packageName
        intent.component = android.content.ComponentName(pkg, handler.className)
        if (checkOtherTasks && !action.silent && !reserve(pkg)) return@withContext SystemActionResult(IN_USE_BY_OTHER, pkg)
        val alarms = a11y.getSystemService(AlarmManager::class.java)
        val alarmBefore = runCatching { alarms?.nextAlarmClock?.triggerTime }
        val id = display.get().displayId
        val topBefore = ScreenReader.topPackage(windows())
        val beforeTree = treeHash()
        val startedAt = System.nanoTime()
        val w = spill.armSpillWatch()
        // The page that takes over may need a permission (setting an alarm) that shell may lack: prepare one that launches as Aira
        val asAira = PendingIntent.getActivity(a11y, SYSTEM_ACTION_REQUEST, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Quietly set ones (alarms, timers) do not open UI and are not muted: the clock must ring when due
        if (!action.silent) beforeOpen(pkg, null)
        val code = runCatching { shell.startSystemAction(id, intent, asAira) }.getOrDefault(ShellService.START_ERROR)
        if (code != ShellService.START_OK && !action.silent) notOpened(pkg, null)
        when (code) {
            ShellService.START_OK -> Unit
            ShellService.START_IN_USE_ON_MAIN -> return@withContext SystemActionResult(ActionResult.Failed("app_in_use_by_user"), pkg)
            ShellService.START_IN_USE_BY_OTHER -> return@withContext SystemActionResult(IN_USE_BY_OTHER, pkg)
            ShellService.START_UNRESOLVED -> return@withContext SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
            else -> return@withContext SystemActionResult(ActionResult.Failed("launch_failed"), pkg)
        }
        if (!action.silent) frameGuardSince = startedAt
        fun top() = ScreenReader.topPackage(windows())
        var alarmAfter = alarmBefore.getOrNull()
        if (action is SystemAction.SetAlarm && alarmBefore.isSuccess) {
            // The clock app usually writes in the background and registers later: wait for the system's next alarm to change, for a short while at most
            val deadline = SystemClock.uptimeMillis() + ALARM_WAIT_MS
            while (SystemClock.uptimeMillis() < deadline) {
                alarmAfter = runCatching { alarms?.nextAlarmClock?.triggerTime }.getOrNull()
                if (alarmAfter != alarmBefore.getOrNull()) break
                delay(ALARM_POLL_MS)
            }
        } else if (!action.silent) {
            val deadline = SystemClock.uptimeMillis() + LAUNCH_WAIT_MS
            while (top() != pkg && SystemClock.uptimeMillis() < deadline) delay(POLL_MS)
        }
        waitStable(SETTLE_CAP_MS)
        val landed = top() == pkg
        // It should have been set quietly, but the app's UI showed up on screen
        val showing = action.silent && landed && topBefore != pkg
        if (!action.silent || showing) {
            val changed = top() != topBefore || treeHash() != beforeTree
            if (changed) awaitFrameAfter(startedAt) else frameGuardSince = null
        }
        if (landed && (!action.silent || showing)) {
            targetPackage = pkg
            requestedUser = null
            val task = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
            _target.value = TargetApp(pkg, task, userOf(task))
        }
        val hint = if (!action.silent && !landed) hintNotInFront(top(), pkg) else null
        SystemActionResult(
            ok(hint = hint, spill = spill.takeSpill(w)), handledBy = pkg,
            nextAlarmBefore = alarmBefore.getOrNull(), nextAlarmAfter = alarmAfter, alarmReadable = alarmBefore.isSuccess, showing = showing,
        )
    }

    override suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult =
        withContext(Dispatchers.IO) { CalendarBulkWriter.insert(a11y, events) }

    internal fun hintNotInFront(top: String?, expected: String) =
        "$expected took the action, but the screen shows ${top ?: "no app yet"}. Observe before acting."

    // ---------- Scroll wheel ----------

    override suspend fun setWheel(ref: String, snapshotId: String, value: String): WheelOutcome = withContext(Dispatchers.IO) {
        if (!hasDisplay) return@withContext WheelOutcome(false, null, null, 0, "none", error = "no_app_open")
        val (node, _) = resolve(ref, snapshotId) ?: return@withContext WheelOutcome(false, null, null, 0, "none", error = "ref_expired")
        val driver = WheelDriver(
            screenWidth, screenHeight,
            quiet = { q, cap -> withEventClock { it.awaitQuiet(q, cap) } },
            // Slow drag: when paced, slow down to a stop at the end and do not fling on release to avoid overshooting; when a slow drag cannot move it, switch to a quick swipe
            drag = { points, slow -> drag(points, if (slow) WHEEL_DRAG_MS else WHEEL_SWIPE_MS, bow = false) },
            ocr = { readVisibleText() },
            imeShown = { textInput.imeBox() != null },
            back = { runCatching { shell.injectKey(displayId, KeyEvent.KEYCODE_BACK) }.getOrDefault(false) },
        )
        driver.set(node, value)
    }

    // ---------- Which one to open ----------

    /** Package of the topmost readable window (any type: some system choosers are application windows, some are system windows). */
    internal fun topWindowPackage(): String? =
        ScreenReader.contentWindows(windows()).firstNotNullOfOrNull { it.root?.packageName?.toString() }

    /**
     * After opening [packageName] the system asks which one to open: the top became a window of another system package ([before] is the top before opening), and an option in the window mentions this app's name.
     * Null if not. Only system packages count: another app's window mentioning the name does not.
     */
    internal fun chooserOf(packageName: String, before: String?): LaunchChoice? {
        val w = ScreenReader.contentWindows(windows()).firstOrNull { it.root != null } ?: return null
        val pkg = w.root?.packageName?.toString() ?: return null
        if (pkg == packageName || pkg == before || !isSystemPackage(pkg)) return null
        val label = appLabel(packageName) ?: return null
        val elements = ScreenReader.read(listOf(w), screenWidth, screenHeight).entries.map { it.element }
        val options = LaunchChooser.options(label, elements, profiles?.get(packageName).orEmpty()) ?: return null
        return LaunchChoice(pkg, options)
    }

    /** The topmost readable window became a system package's (not [packageName], not the pre-launch [before]): that package; null if not. */
    internal fun systemPickerOf(packageName: String, before: String?): String? {
        val pkg = topWindowPackage() ?: return null
        return pkg.takeIf { it != packageName && it != before && isSystemPackage(it) }
    }

    internal val systemPackages = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** The system's built-in packages; for packages Aira cannot see itself (package visibility from Android 11) ask the built-in helper. */
    internal fun isSystemPackage(pkg: String): Boolean = pkg in systemPickers || systemPackages.getOrPut(pkg) {
        val flags = runCatching { a11y.packageManager.getApplicationInfo(pkg, 0).flags }.getOrNull()
        if (flags != null) flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        else runCatching { shell.isSystemPackage(pkg) }.getOrDefault(false)
    }

    internal fun appLabel(pkg: String): String? = runCatching {
        val pm = a11y.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Apps also installed in other users (package name -> names of those users); the first time ask the built-in helper, then use this. Not remembered when the answer cannot be obtained, so ask again next time. */
    @Volatile internal var profiles: Map<String, List<String>>? = null

    override suspend fun otherProfiles(): Map<String, List<String>> = withContext(Dispatchers.IO) {
        profiles ?: readProfiles()?.also { profiles = it }.orEmpty()
    }

    internal fun readProfiles(): Map<String, List<String>>? {
        val me = myUser
        val users = AppProfiles.parseUsers(runCatching { shell.listUsers() }.getOrNull() ?: return null).filter { it.id != me && it.running }
        return AppProfiles.alsoIn(users.associateWith { u ->
            AppProfiles.parsePackages(runCatching { shell.listPackages(u.id) }.getOrNull() ?: return null)
        })
    }

    /** Another copy of the app that can be opened (rules in [AppCopies], the built-in helper decides which users' copies are usable); asked fresh each time, empty if it cannot be obtained. */
    override suspend fun appCopies(): List<AppCopy> = withContext(Dispatchers.IO) {
        runCatching { AppCopyReader.read(shell, listApps()) }.getOrNull().orEmpty()
            .also { copies -> copiedPackages = copiedPackages + copies.map { it.packageName } }
    }

    /** Packages that have had another copy listed: whether it switched to another copy ([switchedTo]) is only asked for these. */
    @Volatile internal var copiedPackages: Set<String> = emptySet()

    /** The user a task belongs to; -1 if the task does not exist or cannot be obtained. */
    internal fun userOf(task: Int): Int = if (task < 0) -1 else runCatching { shell.userOfTask(task) }.getOrDefault(-1)

    // ---------- Verification ----------

    /**
     * Performs the action, waits for the UI to settle and compares fingerprints before and after; then checks whether the foreground was switched away. The main screen is watched before and after the action: if the action opened an app on the user's main screen it is moved back,
     * and the result reports opened (see [takeSpill]). If the previous action opened something on the main screen only after a while, this action is not performed and the screen change is reported first.
     */
    internal suspend fun verified(
        relocatedTo: String? = null,
        fallback: (suspend (EventClock) -> Boolean)? = null,
        retryWhenUnchanged: Boolean = true,
        action: suspend () -> Boolean,
    ): ActionResult {
        spill.lateSpill()?.let { return ActionResult.Failed("opened_elsewhere", spill.hintLateSpill(it.opened)) }
        val beforeTree = treeHash()
        val beforeFrame = frameSignature()
        // Only actions that may be tapped again need the foreground package name and input method bounds recorded before the action; other actions do not read windows twice for nothing
        val backup = fallback?.takeIf { retryWhenUnchanged }
        val beforePkg = backup?.let { ScreenReader.topPackage(windows()) }
        val beforeIme = if (backup != null) textInput.imeBounds() else null
        val w = spill.armSpillWatch()
        val changed = withEventClock { clock ->
            clock.mark()
            if (action()) {
                val retry: (suspend () -> Boolean)? = if (backup != null) {
                    {
                        if (!handedOver() && ScreenReader.topPackage(windows()) == beforePkg && textInput.imeBounds() == beforeIme) {
                            backup(clock)
                        } else false
                    }
                } else null
                awaitChange(clock, beforeTree, beforeFrame, retry)
            } else if (fallback != null) {
                if (fallback(clock)) awaitChange(clock, beforeTree, beforeFrame) else null
            } else {
                null
            }
        } ?: return ActionResult.Failed("action_failed")
        // If another was opened from within a moved-back task, count it too
        val profile = spill.adoptFromAdopted(w)
        val spilled = spill.takeSpill(w)
        return ok(changed = changed || spilled?.opened?.pulledBack == true, relocatedTo = relocatedTo, spill = spilled, inProfile = profile)
    }

    // ---------- Opened on the user's main screen ----------

    /**
     * The one time the system asked on the user's main screen which one to open and waited for the user: [taskId] the task of the window that asked, [packageName] its package, [app] which app it asked about,
     * [topBefore] the top task on the main screen before it appeared, [agentTop] the top task on Aira's display then, [since] when it appeared.
     * The chooser is never moved: after a move it would rebuild for the new display and some close themselves on rebuild; Aira also does not reopen it for another app (the opener must be the original app).
     */
    class UserPick(val taskId: Int, val packageName: String, val app: String?, val topBefore: Int, val agentTop: Int, val since: Long)

    /** After the user chose: the chosen app needs the user's own handling ([NeedsUser], stays on the main screen); the rest are dealt with (the result is reported at the next read or action). */
    sealed interface PickResult {
        data object Settled : PickResult
        class NeedsUser(val taskId: Int, val packageName: String, val app: String?, val userId: Int) : PickResult
    }

    /** Sub-object for "app opened on the user's main screen": move back / wait for the user to choose, see [ScreenSpill]. */
    internal val spill = ScreenSpill(this)

    /** Currently waiting for the user to choose on the main screen; the task stops accordingly and the capsule asks the user to choose. */
    val userPick: StateFlow<UserPick?> get() = spill.userPick

    /**
     * Called before the next screen-changing action of a task: waits for the user to finish choosing on the main screen (watching the main screen until then). After the choice, ordinary pages opened on the main screen are moved back to Aira's display
     * (moved only; the opener is still the original app); ones needing the user's own handling (password needed, window unreadable, like payment or fingerprint) stay on the main screen and return [PickResult.NeedsUser];
     * ones opened on Aira's display are counted too; if the user dismissed the question, say so truthfully. Null when not waiting.
     */
    suspend fun awaitUserPick(): PickResult? = spill.awaitUserPick()

    /** After the user finished ([PickResult.NeedsUser]) and tapped continue: if it is still on the main screen move it back to Aira's display and carry on; if it has closed, say so truthfully. */
    suspend fun afterUserStep(r: PickResult.NeedsUser) = spill.afterUserStep(r)

    /** After the UI is stable compares fingerprints (rules in [ChangeWait]); returns true immediately once a change is confirmed. */
    internal suspend fun awaitChange(
        clock: EventClock,
        beforeTree: Long,
        beforeFrame: IntArray?,
        fallback: (suspend () -> Boolean)? = null,
    ): Boolean =
        ChangeWait.awaitStableChange(
            now = SystemClock::uptimeMillis,
            sleep = { delay(it) },
            frame = ::frameSignature,
            quietForMs = clock::quietForMs,
            treeChanged = { treeHash() != beforeTree },
            beforeFrame = beforeFrame,
            fallback = fallback,
        )

    /** When the foreground is not the target app, nor a system page or system chooser it launched, returns the current foreground package and whether the target app opened it. */
    internal fun switchedTo(): AppSwitch.Switch? {
        val target = _target.value
        return AppSwitch.switchedTo(
            targetPackage,
            ScreenReader.topPackage(windows()),
            // Ones moved back from the user's main screen (and opened from within them) also count as opened by the target app
            sameTask = {
                val top = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
                top >= 0 && (target != null && target.taskId == top || top in spill.adopted)
            },
            partOfTask = chooserPackage?.let { systemPickers + it } ?: systemPickers,
            settingsPage = { it == settingsPackage },
            // The same app installed twice: the top becoming the copy in another user (not the target task, not a moved-back one) also counts as switched away
            // Only ask about tasks when the target is another copy, or this app has had another copy listed (an app with one copy does not ask two extra times per action)
            otherCopy = {
                target != null && target.userId >= 0 && (target.userId != myUser || target.packageName in copiedPackages) && run {
                    val top = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
                    top >= 0 && top != target.taskId && top !in spill.adopted && userOf(top).let { it >= 0 && it != target.userId }
                }
            },
        )
    }

    /**
     * When opening, the target app had not reached the foreground yet (the system asked which one to open first, or slow launch), and it later reached the top: record its task id
     * so the task service can mute and watch whether it gets moved away.
     */
    internal suspend fun adoptTargetTask(): String? {
        val t = _target.value ?: return null
        if (t.taskId >= 0 || foregroundTaskPackage() != t.packageName) return null
        val task = runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)
        if (task < 0) return null
        val user = userOf(task)
        _target.value = TargetApp(t.packageName, task, user)
        // The system asked which one to open (two copies installed): report which copy was opened
        return spill.inProfileOf(t.packageName, user)
    }

    /** Action result carrying "switched away or not"; [spill] is the app this action opened on the user's main screen, [inProfile] see [ActionResult.Ok.inProfile]. */
    internal suspend fun ok(
        changed: Boolean? = null, relocatedTo: String? = null, verification: Verification? = null,
        hint: String? = null, secret: Boolean = false, spill: ScreenSpill.Spill? = null, inProfile: String? = null,
    ): ActionResult.Ok {
        val adopted = adoptTargetTask()
        val shown = shownCopy()
        val profile = adopted ?: inProfile ?: shown?.first
        val sw = switchedTo()
        return ActionResult.Ok(
            changed = changed, appSwitched = sw?.packageName, switchedByTarget = sw?.byTarget == true,
            relocated = relocatedTo != null, relocatedTo = relocatedTo, verification = verification, hint = hint, secret = secret,
            chooser = spill?.chooser, opened = spill?.opened, inProfile = profile,
            profileUser = shown?.second, requestedUser = requestedUser.takeIf { shown != null },
        )
    }

    /** The user copy wanted when opening an app (the other copy); null if the original copy is wanted or this is not an app open. */
    @Volatile internal var requestedUser: Int? = null

    /**
     * When the target app has two copies installed (another copy listed and wanted, or what is opened is the other copy), which copy is on Aira's display now: (inProfile, owning user).
     * Null if only one copy is installed, the top is not it, or it cannot be read; apps with one copy are not asked extra.
     */
    internal fun shownCopy(): Pair<String, Int>? {
        val t = _target.value ?: return null
        if (requestedUser == null && t.packageName !in copiedPackages && (t.userId < 0 || t.userId == myUser)) return null
        if (foregroundTaskPackage() != t.packageName) return null
        val user = userOf(runCatching { shell.topTaskId(displayId) }.getOrDefault(-1)).takeIf { it >= 0 } ?: return null
        return (if (user == myUser) OpenedElsewhere.MAIN_PROFILE else OpenedElsewhere.OTHER_PROFILE) to user
    }

    // ---------- Resolving indexes ----------

    /**
     * Resolves an index into an actionable node; when re-located, the second value is the found element's current name, otherwise null.
     * If the node in the latest snapshot is still there and unchanged it is used directly; if the snapshot is stale or the node changed, find the unique match in the current UI by the original element's features.
     */
    internal fun resolve(ref: String, snapshotId: String): Pair<AccessibilityNodeInfo, String?>? {
        val (entry, snapshot) = when (val l = ids.lookup(ref, snapshotId)) {
            is NodeIds.Lookup.Unknown -> return null
            is NodeIds.Lookup.Current -> {
                if (unchanged(l.entry)) return l.entry.node to null
                l.entry to l.snapshot
            }
            is NodeIds.Lookup.Old -> l.entry to l.snapshot
        }
        val now = read()
        return when (val r = relocate(entry.locator, snapshot.locators, now.entries.map { it.locator }, min(screenWidth, screenHeight))) {
            is Relocation.Found -> now.entries[r.index].let { it.node to it.element.name }
            else -> null
        }
    }

    /** The node is still there, and its type, name, resource ID and position are all the same as at snapshot time (after list recycling the same node may hold different content). */
    internal fun unchanged(entry: NodeEntry): Boolean {
        val n = entry.node
        if (!n.refresh()) return false
        val now = ScreenReader.locatorOf(n, screenWidth, screenHeight) ?: return false
        return now == entry.locator.copy(context = null)
    }

    internal sealed interface Field {
        /** [tapped]: the given element is not an input field itself; the real input field appeared (or got focus) after tapping it. */
        class Found(val node: AccessibilityNodeInfo, val tapped: Boolean = false, val relocatedTo: String? = null) : Field
        class Missing(val reason: String) : Field
    }

    /**
     * Finds the field to type into. With an index: the element itself or an input field inside it; if neither, and it looks like an input entry (the "fake search box" on a home page:
     * clickable, not a button, with a hint or a search-like name), tap it first, and only if the tap succeeds and a focused input field that was not there before appears, use that field.
     * With no index: the field that currently has input focus.
     */
    internal suspend fun findField(ref: String?, snapshotId: String?, tapToFocus: Boolean = true): Field {
        if (ref != null && snapshotId != null) {
            val (node, relocatedTo) = resolve(ref, snapshotId) ?: return Field.Missing("ref_expired")
            val editable = if (ScreenReader.canSetText(node)) node
                else descendant(node) { ScreenReader.canSetText(it) && visibleInputTarget(it) }
            if (editable != null) {
                if (!editable.refresh() || !visibleInputTarget(editable)) return Field.Missing(EDITOR_NOT_VISIBLE)
                return Field.Found(editable, relocatedTo = relocatedTo)
            }
            if (!tapToFocus || !looksLikeInputEntry(node)) return Field.Missing("not_editable")
            val focusedBefore = focusedEditable()
            val clicked = withEventClock { clock ->
                clock.mark()
                click(node).also { if (it) clock.awaitQuiet(QUIET_MS, FOCUS_WAIT_MS) }
            }
            val now = focusedField()
            return when {
                clicked && now is Field.Found && now.node != focusedBefore ->
                    Field.Found(now.node, tapped = true, relocatedTo = relocatedTo)
                clicked && now is Field.Missing && now.reason == EDITOR_NOT_VISIBLE -> now
                else -> Field.Missing("not_editable")
            }
        }
        return focusedField()
    }

    /** Features used to recognise "the same input field": type, resource ID, position and size. */
    internal data class FieldShape(
        val pkg: String?, val windowId: Int, val cls: String?, val rid: String?, val rect: Rect,
    ) {
        companion object {
            fun of(n: AccessibilityNodeInfo) =
                FieldShape(n.packageName?.toString(), n.windowId, n.className?.toString(), n.viewIdResourceName,
                    Rect().also(n::getBoundsInScreen))
        }
    }

    internal fun sameField(a: FieldShape, n: AccessibilityNodeInfo): Boolean {
        val b = FieldShape.of(n)
        if (a.pkg != b.pkg || a.windowId != b.windowId || a.cls != b.cls || a.rid != b.rid) return false
        // Size must be almost the same; position may shift a little across the page (the page often moves up while typing), with the same upper limit as index re-location
        val short = min(screenWidth, screenHeight)
        val sizeTol = short * SAME_FIELD_SIZE
        val moveTol = short * RELOCATE_MAX_SHIFT
        return kotlin.math.abs(a.rect.width() - b.rect.width()) <= sizeTol && kotlin.math.abs(a.rect.height() - b.rect.height()) <= sizeTol &&
            kotlin.math.hypot((a.rect.centerX() - b.rect.centerX()).toDouble(), (a.rect.centerY() - b.rect.centerY()).toDouble()) <= moveTol
    }

    /** Looks like an input entry: clickable, not a button class, with a hint or a search-like name. */
    internal fun looksLikeInputEntry(n: AccessibilityNodeInfo): Boolean {
        val target = ancestorOrSelf(n) { it.isClickable } ?: return false
        val cls = target.className?.toString().orEmpty()
        if (cls.endsWith("Button")) return false
        if (ScreenReader.placeholderOf(n) != null || !n.hintText.isNullOrBlank()) return true
        val name = ScreenReader.ownLabel(n) ?: ScreenReader.ownLabel(target) ?: return false
        return SEARCH_WORDS.any { name.contains(it, ignoreCase = true) }
    }

    /**
     * Something on this display has input focus (even if not an input field in the tree, e.g. an app that draws its own UI and holds focus as a whole), or the input method is showing.
     * If neither, a key press has no field to go to: an input field not visible in the tree can only receive paste when it has focus.
     */
    internal fun somethingHoldsInputFocus(): Boolean =
        textInput.imeBounds() != null || focusedInput() != null

    internal fun focusedInput(): AccessibilityNodeInfo? {
        val content = ScreenReader.contentWindows(windows())
        val focusedWindow = content.firstOrNull { it.isFocused }
        if (focusedWindow != null) return focusedWindow.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        return content.firstNotNullOfOrNull { it.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
    }

    internal fun visibleInputTarget(node: AccessibilityNodeInfo): Boolean =
        node.isEnabled && ScreenReader.locatorOf(node, screenWidth, screenHeight) != null

    /** Keep a known hidden native editor distinct from a custom editor absent from the tree. */
    internal fun focusedField(): Field {
        val focus = focusedInput() ?: return Field.Missing(NO_FOCUS)
        val editor = if (ScreenReader.canSetText(focus)) focus
            else descendant(focus) { it.isFocused && ScreenReader.canSetText(it) } ?: return Field.Missing(NO_FOCUS)
        return if (editor.refresh() && visibleInputTarget(editor)) Field.Found(editor) else Field.Missing(EDITOR_NOT_VISIBLE)
    }

    internal fun focusedEditable(): AccessibilityNodeInfo? = (focusedField() as? Field.Found)?.node

    internal fun blockedFocusedEditor(): Boolean = (focusedField() as? Field.Missing)?.reason == EDITOR_NOT_VISIBLE

    // ---------- Low-level operations ----------

    internal fun isClickableTarget(node: AccessibilityNodeInfo): Boolean =
        node.isEnabled && (node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })

    /** When a coordinate tap has no effect, look up the smallest clickable control at that point and use an accessibility click instead; do not retry when it hits an external/irreversible button or a large container. */
    internal fun clickNodeAt(x: Int, y: Int, clock: EventClock): Boolean {
        if (!hasDisplay || handedOver() || textInput.imeBounds()?.contains(x, y) == true) return false
        val window = ScreenReader.contentWindows(windows()).firstOrNull {
            Rect().also(it::getBoundsInScreen).contains(x, y)
        }?.takeIf { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return false
        val entries = ScreenReader.read(listOf(window), screenWidth, screenHeight).entries
        val rect = Rect()
        val hitEntries = entries.filter { entry ->
            entry.node.getBoundsInScreen(rect)
            rect.intersect(0, 0, screenWidth, screenHeight) && rect.contains(x, y)
        }
        if (hitEntries.isEmpty()) return false
        if (hitEntries.any { ClickFallback.mayBeOutward(it.element.name, it.locator.resourceId, clickable = it.element.clickable) }) return false
        val seen = HashSet<AccessibilityNodeInfo>()
        val candidates = mutableListOf<ClickFallback.Candidate<AccessibilityNodeInfo>>()
        for (entry in hitEntries) {
            val target = ancestorOrSelf(entry.node) { isClickableTarget(it) } ?: continue
            if (!seen.add(target) || !target.isVisibleToUser) continue
            target.getBoundsInScreen(rect)
            if (!rect.intersect(0, 0, screenWidth, screenHeight) || rect.isEmpty) continue
            candidates += ClickFallback.Candidate(
                item = target,
                left = rect.left, top = rect.top, right = rect.right, bottom = rect.bottom,
                label = ScreenReader.labelOf(target).ifBlank { entry.element.name.ifBlank { null } },
                resourceId = target.viewIdResourceName ?: entry.locator.resourceId,
                scrollable = target.isScrollable,
                webView = target.className == WEB_VIEW,
            )
        }
        val picked = ClickFallback.pickTarget(x, y, screenWidth, screenHeight, candidates) ?: return false
        clock.mark()
        return picked.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** Prefer clicking the node (or the nearest clickable ancestor); if that fails, do a gesture at its center, finally inject touch. */
    internal suspend fun click(node: AccessibilityNodeInfo): Boolean {
        val target = ancestorOrSelf(node) { isClickableTarget(it) }
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val rect = android.graphics.Rect().also { node.getBoundsInScreen(it) }
        return touch(pacing.within(rect.left, rect.top, rect.right, rect.bottom))
    }

    internal suspend fun tapAt(x: Int, y: Int): Boolean = touch(pacing.near(x, y))

    /** Tap at this point: pause first before touch-down, hold for a short random time. When the accessibility gesture fails, the built-in helper injects touch. */
    internal suspend fun touch(at: Pair<Int, Int>): Boolean {
        val (x, y) = at
        delay(pacing.approach())
        val press = pacing.press()
        if (a11y.gesture(displayId, Path().apply { moveTo(x.toFloat(), y.toFloat()) }, press)) return true
        if (pacing.paced && injectStroke(listOf(GesturePacing.Point(x.toDouble(), y.toDouble(), 0), GesturePacing.Point(x.toDouble(), y.toDouble(), press)))) return true
        return shell.injectTap(displayId, x, y)
    }

    /**
     * One finger swipes along [points]. With pacing, [GesturePacing.stroke] schedules each point's time and the built-in helper injects point by point (the app sees a real fast-then-slow speed);
     * when the helper cannot inject, falls back to an accessibility gesture along the same arc (the system moves at uniform speed along the path, just without the fast/slow). Without pacing it is as before: the accessibility gesture moves along the polyline at uniform speed for the given duration.
     */
    internal suspend fun drag(points: List<Pair<Int, Int>>, durationMs: Long, bow: Boolean): Boolean {
        if (!pacing.paced) return a11y.gesture(displayId, pathOf(points), durationMs)
        delay(pacing.approach())
        val stroke = pacing.stroke(points.map { it.first.toDouble() to it.second.toDouble() }, durationMs, bow, screenWidth to screenHeight)
        if (injectStroke(stroke.points)) return true
        return a11y.gesture(displayId, pathOf(stroke.points.map { it.x.roundToInt() to it.y.roundToInt() }), stroke.durationMs)
    }

    internal fun injectStroke(points: List<GesturePacing.Point>): Boolean = runCatching {
        shell.injectStroke(
            displayId,
            IntArray(points.size) { points[it].x.roundToInt() },
            IntArray(points.size) { points[it].y.roundToInt() },
            LongArray(points.size) { points[it].t },
        )
    }.getOrDefault(false)

    internal fun pathOf(points: List<Pair<Int, Int>>) = Path().apply {
        moveTo(points.first().first.toFloat(), points.first().second.toFloat())
        points.drop(1).forEach { lineTo(it.first.toFloat(), it.second.toFloat()) }
    }

    /**
     * Editing areas in web pages (contenteditable) only accept real input: SET_TEXT only changes the text on the page, the editor gets no input event,
     * and the app treats it as nothing typed ("Done" does not light up, leaving does not save). For such fields select the original content then paste or press delete.
     */
    internal fun inWebView(node: AccessibilityNodeInfo) = ancestorOrSelf(node) { it.className == WEB_VIEW } != null

    /**
     * Selects the original content then pastes (or presses delete to clear). Returns null when the clipboard cannot be used safely, with no text changed;
     * other results use the three states of [AsciiTextKeys]. If selection fails no delete or paste is sent, to avoid deleting only one character or inserting at the cursor.
     */
    internal fun inputText(node: AccessibilityNodeInfo, text: String): Int? {
        if (!node.refresh() || !visibleInputTarget(node)) return AsciiTextKeys.NOT_SENT
        val before = node.text?.toString().orEmpty()
        fun selectAll(): Boolean {
            if (!node.refresh() || !visibleInputTarget(node) || node.text?.toString().orEmpty() != before) return false
            if (before.isEmpty()) return true
            val range = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, before.length)
            }
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, range)
        }
        if (text.isEmpty()) {
            if (before.isEmpty()) return AsciiTextKeys.DISPATCHED
            if (!selectAll()) return AsciiTextKeys.NOT_SENT
            if (!node.refresh() || !visibleInputTarget(node)) return AsciiTextKeys.NOT_SENT
            return if (shell.injectKey(displayId, KeyEvent.KEYCODE_DEL)) AsciiTextKeys.DISPATCHED else AsciiTextKeys.UNCONFIRMED
        }
        return withClipboardText(text) {
            if (!selectAll()) return@withClipboardText AsciiTextKeys.NOT_SENT
            if (!node.refresh() || !visibleInputTarget(node)) return@withClipboardText AsciiTextKeys.NOT_SENT
            // A standard action returning false may still have had an effect; treat as uncertain, do not send the shortcut again.
            if (!node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return@withClipboardText AsciiTextKeys.UNCONFIRMED
            // The app reads the clipboard asynchronously: wait for the text to change before restoring, for a short while at most
            val deadline = SystemClock.uptimeMillis() + PASTE_WAIT_MS
            while (SystemClock.uptimeMillis() < deadline) {
                if (node.refresh() && node.text?.toString().orEmpty() != before) break
                Thread.sleep(POLL_MS)
            }
            AsciiTextKeys.DISPATCHED
        }
    }

    /** Runs synchronously holding the global clipboard lock; after setting, a backup is kept whatever the result, and the held flag and encrypted backup are cleared only when restore is confirmed complete. */
    internal fun withClipboardText(text: String, action: () -> Int): Int? {
        clipLock.lock()
        try {
            clipHeld(true)
            val set = runCatching { shell.setClipText(text) }.getOrDefault(ShellService.CLIP_FAILED)
            runCatching { shell.savedClipText() }.getOrNull()?.let { clipSaved(it, text) }
            if (set != ShellService.CLIP_SET) return null
            return action()
        } finally {
            val restored = runCatching { shell.restoreClip() }.getOrDefault(false)
            try {
                if (restored) clipHeld(false)
            } finally {
                clipLock.unlock()
            }
        }
    }

    internal fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        if (!node.refresh() || !visibleInputTarget(node)) return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    internal inline fun ancestorOrSelf(node: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && depth <= MAX_ANCESTORS) {
            if (test(n)) return n
            n = n.parent
            depth++
        }
        return null
    }

    internal fun descendant(node: AccessibilityNodeInfo, test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(node) }
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 500) {
            val n = queue.removeFirst()
            if (test(n)) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return null
    }

    // ---------- Picture ----------

    /** Coarse brightness grid of the preview frame; null when there is no picture. */
    internal fun frameSignature(): IntArray? {
        val bmp = display.current?.frames?.value ?: return null
        return runCatching { FrameMath.lumaGrid(bmp.width, bmp.height, bmp::getPixel) }.getOrNull()
    }

    /** Whether the picture is entirely black; secure windows and virtual display composition failures can both produce such a frame, so it cannot alone tell the cause. */
    internal fun frameBlack(): Boolean? {
        val bmp = display.current?.frames?.value ?: return null
        return runCatching { FrameMath.isBlack(bmp.width, bmp.height, bmp::getPixel) }.getOrNull()
    }

    // ---------- Event clock ----------

    /** Records the time of the latest UI event on this display. */
    internal class EventClock {
        internal val last = AtomicLong(SystemClock.uptimeMillis())
        fun mark() = last.set(SystemClock.uptimeMillis())
        fun quietForMs() = SystemClock.uptimeMillis() - last.get()

        /** Waits until [quietMs] passes with no UI event; returns true if reached within [capMs]. */
        suspend fun awaitQuiet(quietMs: Long, capMs: Long): Boolean {
            val deadline = SystemClock.uptimeMillis() + capMs.coerceAtLeast(0)
            while (true) {
                val now = SystemClock.uptimeMillis()
                val quietFor = now - last.get()
                if (quietFor >= quietMs) return true
                if (now >= deadline) return false
                delay(min(quietMs - quietFor, deadline - now).coerceIn(10, 100))
            }
        }
    }

    /** Runs [block] while subscribed to this display's accessibility events; the subscription is set up before block, so the first events caused by the action are not missed. */
    internal suspend fun <T> withEventClock(block: suspend (EventClock) -> T): T = coroutineScope {
        val clock = EventClock()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            a11y.eventsFor(displayId).collect { if (it.eventType and IGNORED_EVENTS == 0) clock.mark() }
        }
        try {
            block(clock)
        } finally {
            job.cancel()
        }
    }

    internal companion object {
        const val TAG = "AiraScreen"
        /** Tasks that appear on the main screen within this time after the action starts count as opened by this action. */
        const val SPILL_WINDOW_MS = 6_000L
        /**
         * A window counts as a full-screen page only if its width and height are both at least this fraction of the main screen; smaller ones are dialogs, bottom sheets and the like.
         * Left generous: status bar, navigation bar and cutout make even a full-screen app window slightly smaller than the screen, and in landscape the navigation bar is at the side.
         */
        const val FULL_SCREEN_SHARE = 0.8f
        /** A newly appeared window may still be in its opening animation: wait this long and look again to confirm it is never full-screen. */
        const val POPUP_SETTLE_MS = 300L
        const val MAX_USER_TAPS = 32
        /** After the user picks on the main screen chooser, at most how long to wait for the chosen app to come up; how often to check while waiting for the user to choose. */
        const val PICK_WAIT_MS = 3_000L
        const val PICK_POLL_MS = 300L
        /** One that appeared up to this long before the chooser closed also counts as chosen (checking whether the chooser closed is done at intervals). */
        const val PICK_SLACK_MS = 1_000L
        /** After the chosen app comes up, wait at most this long to read its window and see whether the user must handle it. */
        const val PICK_READ_MS = 2_000L
        val NO_APP_OPEN = ActionResult.Failed("no_app_open")
        const val NO_FOCUS = "no_focus"
        const val EDITOR_NOT_VISIBLE = "editor_not_visible"
        const val PER_USER_RANGE = 100_000
        /** The user Aira runs in: the original copy of the app is here. */
        val myUser: Int get() = AppCopyReader.myUser
        const val COPY_NOT_FOUND = "copy_not_found"
        const val COPY_NOT_OPENED = "copy_not_opened"
        const val PASTE_UNAVAILABLE = "paste_unavailable"
        const val INPUT_NOT_SENT = "input_not_sent"
        const val HINT_PASTE_BLOCKED = "The clipboard could not be used safely right now. " +
            "Call hand_to_user so the user can type in this field."
        val IN_USE_BY_OTHER = ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK)

        const val QUIET_MS = 500L

        /** The scrollable content scrolled gently during a dwell must take at least this much of the screen. */
        const val IDLE_MIN_AREA = 0.5

        /** A gentle scroll during a dwell is at least this many pixels (less is not visible). */
        const val IDLE_MIN_PX = 8

        /** Duration of the gentle scroll during a dwell: slow enough to count as a slow drag, settling before the finger lifts. */
        const val IDLE_SCROLL_MS = 900L
        const val CHECK_CAP_MS = 1_500L
        const val SECOND_LOOK_QUIET_MS = 300L
        const val SECOND_LOOK_CAP_MS = 800L
        const val SETTLE_CAP_MS = 2_000L
        const val READBACK_QUIET_MS = 200L
        const val READBACK_CAP_MS = 800L
        const val LAUNCH_WAIT_MS = 5_000L
        const val IN_USE_RETRY_MS = 3_000L
        const val IN_USE_POLL_MS = 500L
        const val POLL_MS = 100L
        /** After setting an alarm, wait for the system's next alarm to change, at most this long, checking this often. */
        const val ALARM_WAIT_MS = 3_000L
        const val ALARM_POLL_MS = 150L
        const val SYSTEM_ACTION_REQUEST = 0x5A
        /** Duration of the scroll wheel drag: not shorter than the slow-drag duration in the pacing, already stopped on release. */
        const val WHEEL_DRAG_MS = 1_000L
        /** Duration of the quick swipe when a slow drag cannot move it (like a human hand flicking a wheel). */
        const val WHEEL_SWIPE_MS = 400L
        const val TYPE_ATTEMPTS = 2
        const val WEB_VIEW = "android.webkit.WebView"
        const val PASTE_WAIT_MS = 1_500L
        const val PASTE_MENU_MIN_HOLD_MS = 800L
        const val PASTE_MENU_WAIT_MS = 3_000L
        const val HINT_PASTE_UNAVAILABLE = "This field only receives real input (it needs a paste), but the clipboard could not be used safely, " +
            "so the text may only be displayed and the app may not have received it. Check that the app reacted (e.g. its save button became enabled) " +
            "before relying on it; if it did not, call hand_to_user so the user can type it."
        const val HINT_TAPPED_TO_FOCUS = "The element you gave is not a text field itself, so it was tapped first and the text went into the field that got focus after the tap (often a separate search page). Check which field holds your text before submitting."
        const val HINT_FIELD_REPLACED = "Tapping the field opened a new input in its place (often a separate search page), so the text went into the field that holds focus now. Check which field holds your text before submitting."
        const val HINT_FOCUS_UNCONFIRMED = "The field did not confirm input focus after both focus and tap, so the text was written directly. Trust the readback verification, not the focus state."
        const val FOCUS_WAIT_MS = 2_000L
        const val SAME_FIELD_SIZE = 0.03
        val SEARCH_WORDS = listOf("search", "find")
        const val HINT_READBACK_FROZEN = "The field keeps reporting the same text, so what was typed could not be read back; " +
            "but new text containing it appeared on the screen after typing (e.g. suggestions), so the app seems to have received it. Observe to check before submitting."
        const val HINT_SHARE_PICKER = "The system is asking which of the app's share screens to use (the screen lists them). " +
            "Tap the one the task needs (for a message, the one that sends to a contact or chat); do not share again."
        const val HINT_COLD_IGNORED = "coldIgnored: app has a task outside Aira's screen, so it was not restarted (that would wipe the user's state there). It was opened as-is; navigate back to its start screen yourself if needed."
        const val MAX_ANCESTORS = 8

        // Hover, touch exploration, gesture recognition and accessibility focus are not changes to the UI content
        const val IGNORED_EVENTS = AccessibilityEvent.TYPE_VIEW_HOVER_ENTER or AccessibilityEvent.TYPE_VIEW_HOVER_EXIT or
            AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START or AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END or
            AccessibilityEvent.TYPE_GESTURE_DETECTION_START or AccessibilityEvent.TYPE_GESTURE_DETECTION_END or
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START or AccessibilityEvent.TYPE_TOUCH_INTERACTION_END or
            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED or AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED
    }
}

/** Apps that can be opened on the desktop (package name, display name), not including Aira itself; uses only the package manager, no built-in helper or accessibility. */
fun launchableApps(pm: android.content.pm.PackageManager, ownPackage: String): List<Pair<String, String>> {
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(launcher, 0)
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .filter { it.first != ownPackage }
        .distinctBy { it.first }
        .sortedBy { it.second }
}
