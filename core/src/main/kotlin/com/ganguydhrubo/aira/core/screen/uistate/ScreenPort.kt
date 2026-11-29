package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.screen.visual.FrameGrid
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val DOUBLE_TAP_UNSUPPORTED = "double_tap_unsupported"

/** Gap between two taps: short enough to count as a double tap (Android's double-tap window is 300 ms). */
const val DOUBLE_TAP_GAP_MS = 120L

/** Default duration of a swipe gesture. */
const val DEFAULT_SWIPE_MS = 400L

/** Inverse of the tap conversion: n = round(p*999/(size-1)), clamped to 0-999. */
fun normalize(p: Int, size: Int): Int {
    if (size <= 1) return 0
    return min(999, max(0, (p * 999.0 / (size - 1)).roundToInt()))
}

/**
 * One element on the screen. ref looks like "@e3"; center is in pixels (used inside the port, converted to 0-999 before going to the model); bounds is [l,t,r,b], already normalised to 0-999.
 * [hint]: the field shows a hint/preset text (name is that text), not something already typed.
 * [focused]: has input focus (Enter and Space act on it).
 * [secret]: password field.
 * [placeholder]: the field's own hint text (stays after typing, unrelated to the current [name]); null if none.
 * [searchField]: the control is a search box by its own semantics (web type=search, role=searchbox, Enter key labelled search; Android search widget).
 * [states]: states that are true for the control right now (names from [UiStates]: selected, checked, expanded, pressed, disabled); a toggle flip shows up when judging an action's effect.
 */
data class UiElement(
    val ref: String,
    val role: String,
    val name: String,
    val centerX: Int,
    val centerY: Int,
    val bounds: List<Int>,
    val resourceId: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val hint: Boolean = false,
    val focused: Boolean = false,
    /** Keyboard shortcut the page declares for this control (aria-keyshortcuts, accesskey turned into Alt+key), written like the key of web_interact. */
    val keyShortcuts: List<String> = emptyList(),
    val secret: Boolean = false,
    val placeholder: String? = null,
    val searchField: Boolean = false,
    val states: Set<String> = emptySet(),
) {
    /** A node with no name that is not interactive carries no information for the model. */
    val meaningful: Boolean get() = name.isNotBlank() || clickable || editable || scrollable
}

/** Names of control states, shared by phone and web. */
object UiStates {
    const val CHECKED = "checked"
    const val SELECTED = "selected"
    const val EXPANDED = "expanded"
    const val PRESSED = "pressed"
    const val DISABLED = "disabled"
    val ALL = setOf(CHECKED, SELECTED, EXPANDED, PRESSED, DISABLED)
}

/**
 * [changedDuringRead]: the screen differed before and after reading this list (the page is moving), so the list may not match the screen.
 * [protected]: there is clear evidence the current page is protected from screenshots by the system, so the picture cannot be seen.
 * [captureError]: the picture cannot be used as current content, but there is no evidence it is screenshot protection; the value is a generic error code.
 * The accessibility elements that were read can still be used; a black or stale frame must not go to the vision model.
 * [hasWindow]: an app window is on the screen (counts whether or not the root node could be read); only when false and with no elements is the screen truly empty.
 * [web]: page info when reading a web page; empty when reading the phone.
 * [unreadableApp]: package name of the app when the window content cannot be read (secure window, splash screen, shown elsewhere) but the port knows the foreground app from the focused window or top task;
 * null when it can be read or is unknown. With it, "no elements" does not mean "no app opened".
 */
data class ScreenSnapshot(
    val snapshotId: String,
    val packageName: String?,
    val elements: List<UiElement>,
    val width: Int,
    val height: Int,
    val changedDuringRead: Boolean = false,
    val protected: Boolean = false,
    val hasWindow: Boolean = true,
    val web: WebInfo? = null,
    val unreadableApp: String? = null,
    /** Full visible hierarchy of the phone's accessibility windows; web and test ports may omit it. */
    val windows: List<UiWindowTree> = emptyList(),
    /** An app that opened on the user's home screen after the last action and was moved back just before this read (see [OpenedElsewhere]); null if none. */
    val opened: OpenedElsewhere? = null,
    /** The picture is unusable but not confirmed screenshot protection; see [captureError] above. */
    val captureError: String? = null,
)

/**
 * An action made an app open outside Aira's screen, on the user's home screen (the system puts it there when the app is not opened from its own page on Aira's screen).
 * [packageName] is that app (when the system asks which one to open, the package of the asking window), [app] its display name.
 * [pulledBack]: it was moved to Aira's screen, on top; when false it stayed on the user's home screen untouched (the app the user is using, or the system is asking the user).
 * [inProfile]: when the app is installed twice (clone, work profile), which copy opened: [MAIN_PROFILE] the original, [OTHER_PROFILE] the other; null if installed once or unclear.
 * [picker]: what opened is the system's "open with which app" window (the same app installed twice, several apps able to open it, etc.). It is never moved:
 * it is left for the user to choose on their own screen, and the task waits until then; [app] is the name of the app asking (when recognised).
 * [closed]: the user dismissed that question and nothing opened. [byUser]: the chosen app needs the user's own hands; the user handled it on their screen and tapped continue.
 * [needsUser]: what surfaced on the home screen is a dialog the user must handle personally (login check, account confirmation, payment confirmation and the like); it stays on the home screen for them to tap.
 */
data class OpenedElsewhere(
    val packageName: String, val app: String?, val pulledBack: Boolean, val inProfile: String? = null, val picker: Boolean = false,
    val closed: Boolean = false, val byUser: Boolean = false, val needsUser: Boolean = false,
) {
    /** Still on the user's home screen right now (the user is using it, or the system is asking the user). */
    val onUserScreen: Boolean get() = !pulledBack && !closed && !byUser

    fun toJson(): JsonObject = buildJsonObject {
        put("package", packageName)
        app?.let { put("app", it) }
        put("pulledBack", pulledBack)
        if (onUserScreen) put("onUserScreen", true)
        if (needsUser) put("needsUser", true)
        inProfile?.let { put("inProfile", it) }
        if (picker) put("picker", true)
        if (closed) put("closed", true)
        if (byUser) put("byUser", true)
    }

    companion object {
        const val MAIN_PROFILE = "main"
        const val OTHER_PROFILE = "other"
    }
}

/** UI event received from the current task's virtual screen; notification events may come from the whole device. */
data class ScreenEvent(val type: String, val packageName: String?, val text: String?)

/** Text line read by on-device OCR from the current screen image; bounds use the same 0-999 coordinates as accessibility elements; [confidence] is the recogniser's 0-1 confidence, null if none. */
data class VisibleTextLine(val text: String, val bounds: List<Int>, val confidence: Float? = null)

/** Result of a command run by the built-in helper with Android shell identity. */
data class SystemCommandResult(val exitCode: Int, val output: String)

/** Result of reading the field back after typing; UNKNOWN when it cannot be read back (password field, node not readable). */
enum class Verification(val wire: String) { MATCH("match"), MISMATCH("mismatch"), UNKNOWN("unknown") }

sealed interface ActionResult {
    /**
     * The action was sent. The other fields are facts the port verified afterwards; null/false means not verified or not applicable:
     * [changed] whether the screen changed before and after the action; [appSwitched] the current package when the foreground is no longer the target app;
     * [relocated] the ref had expired, so the element was found again in the new screen by its features and acted on, and [relocatedTo] is the found element's current name;
     * [switchedByTarget] the new foreground was opened by the target app in its own task (e.g. sharing to another app), not an outside interruption; [verification] result of reading the typed text back;
     * [hint] extra note from the port about this result (e.g. why it could not be verified), passed to the model as is;
     * [secret] the typing target is a password field (the run log does not record the original text because of this);
     * [settled] for web pages with DevTools: true if the network went idle and the page went quiet after the action, false if it was still not quiet at the limit, null otherwise;
     * [coveredBy] the package of another window covering the opened app, which is already on top (permission dialog, account picker);
     * [chooser] after opening an app the system first asked "which one to open" (the same app installed twice, etc.); the app is not in the foreground until one is chosen;
     * [opened] this action made an app open on the user's home screen (see [OpenedElsewhere]);
     * [inProfile] when the app that just came to the foreground is installed twice, which copy opened (see [OpenedElsewhere.inProfile]): reported after the system asked which one to open,
     * and every time when the target app has listed another copy or the other copy was what was wanted; [profileUser] is the user id the copy on the screen now belongs to,
     * [requestedUser] is the user whose copy was requested when opening (null when the original copy was wanted).
     */
    data class Ok(
        val changed: Boolean? = null,
        val appSwitched: String? = null,
        val relocated: Boolean = false,
        val relocatedTo: String? = null,
        val switchedByTarget: Boolean = false,
        val verification: Verification? = null,
        val hint: String? = null,
        val secret: Boolean = false,
        val settled: Boolean? = null,
        val coveredBy: String? = null,
        val chooser: LaunchChoice? = null,
        val opened: OpenedElsewhere? = null,
        val inProfile: String? = null,
        val profileUser: Int? = null,
        val requestedUser: Int? = null,
    ) : ActionResult

    /** When the ref has expired, reason is "ref_expired". [hint] is the port's extra note (e.g. what is covering the target), appended to the error text as is. */
    data class Failed(val reason: String, val hint: String? = null) : ActionResult
}

/** When opening an app, that app is being used by another task (the same app can be on only one screen at a time). */
const val APP_IN_USE_BY_OTHER_TASK = "app_in_use_by_other_task"

/** Result of [ScreenPort.awaitAppFree]. */
enum class AppWait {
    /** It was released; it can be opened now. */
    Free,
    /** Still occupied at the time limit. */
    TimedOut,
    /** The task holding it is waiting for an app held by this task: nobody would ever get through by waiting, so it did not wait. */
    WouldDeadlock,
    /** This port does not compete with other tasks for apps, so there is nothing to wait for. */
    Unsupported,
}

/** The only entry point for the Agent to observe and operate the phone screen, implemented by the Android module. */
interface ScreenPort {
    val appAccess: com.ganguydhrubo.aira.core.device.access.AppAccessPolicy get() = com.ganguydhrubo.aira.core.device.access.AppAccessPolicy.ALLOW

    /** Only checks window ownership, without reading screen content. Works on an empty screen; refused when there is a window but its owner is unknown. */
    suspend fun checkAppAccess() {}

    suspend fun snapshot(): ScreenSnapshot

    /** Reads one screen without registering refs (refs held by the model are unaffected); used for irreversible-action checks. */
    suspend fun peek(): ScreenSnapshot = snapshot()
    suspend fun screenshotPng(): ByteArray?
    /** Optional on-device text recognition; null means the current picture is unreadable or the port has no OCR. */
    suspend fun readVisibleText(): List<VisibleTextLine>? = null
    suspend fun tapRef(ref: String, snapshotId: String): ActionResult
    suspend fun tapXY(x: Int, y: Int): ActionResult
    /** Double tap (two taps within the system's double-tap window); ports that do not support it report double_tap_unsupported. */
    suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed(DOUBLE_TAP_UNSUPPORTED)
    suspend fun doubleTapXY(x: Int, y: Int): ActionResult = ActionResult.Failed(DOUBLE_TAP_UNSUPPORTED)
    suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult
    suspend fun clearText(ref: String?, snapshotId: String?): ActionResult

    /**
     * Type into the input field at this point ([x], [y] in pixels): tap it first; if the tap yields a focused input field, type as usual; if no input field is visible in the tree, paste through the clipboard
     * and verify by comparing the on-screen text before and after typing; if nothing changed at all after pasting, report point_not_typed (that point is probably not an input field, or did not get focus).
     * By default it taps first and then types by focus, without verifying that point.
     */
    suspend fun typeAt(x: Int, y: Int, text: String): ActionResult =
        tapXY(x, y).let { if (it is ActionResult.Ok) typeText(null, null, text) else it }

    /** Clear the input field at this point, done the same way as [typeAt]. */
    suspend fun clearAt(x: Int, y: Int): ActionResult =
        tapXY(x, y).let { if (it is ActionResult.Ok) clearText(null, null) else it }
    suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = DEFAULT_SWIPE_MS): ActionResult

    /**
     * Gently scroll a little while dwelling ([fraction] of a screen or viewport height, positive is down), without tapping anything. On the web it uses the same native input as scrolling down, without moving the pointer;
     * on the phone it slowly swipes a short distance on the scrollable content that fills most of the screen. When scrolling is inconvenient (dialog showing, keyboard open, an input field has focus, no scrollable content visible) it does not scroll
     * and returns false; true if it scrolled. By default it does not scroll.
     */
    suspend fun idleScroll(fraction: Double): Boolean = false
    /** Multi-touch gesture; each path is a list of pixel points in time order, and all fingers move at the same time. */
    suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult = ActionResult.Failed("unsupported")
    suspend fun back(): ActionResult
    suspend fun pressKey(keyCode: Int): ActionResult
    suspend fun openApp(packageName: String, cold: Boolean = false): ActionResult

    /**
     * Open the copy of [packageName] installed under another user [userId] (clone, work profile, see [appCopies]); otherwise the same as [openApp].
     * Fails with copy_not_found when that user is unavailable or the app is not installed there. Ports that do not support it return unsupported.
     */
    suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean = false): ActionResult = ActionResult.Failed("unsupported")

    /**
     * When [packageName] (the copy under another user [userId]; null is the original copy) is being used by another task ([APP_IN_USE_BY_OTHER_TASK]),
     * wait up to [timeoutMs] for it to be released. It only waits and does not open: once the wait ends the caller opens it again. When the task holding it is itself waiting for an app held by this task
     * (waiting on each other, nobody gets through) it does not wait and returns [AppWait.WouldDeadlock] at once. Ports that do not compete with other tasks for apps return [AppWait.Unsupported].
     */
    suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait = AppWait.Unsupported

    /**
     * Open a link or an Android settings page on the Agent's screen (when [action] is null, open [uri] with VIEW); [packageName] limits which app opens it.
     * Failure reasons: link_unresolved (no app can open it), invalid_link, app_in_use_by_user. Ports that do not support it return unsupported.
     */
    suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult = ActionResult.Failed("unsupported")

    /**
     * Share a piece of text to [packageName] (ACTION_SEND text/plain), opening its share page on the Agent's screen; it only opens, it does not send.
     * Fails with cannot_share when the app has no page that receives text shares; otherwise the same as [openApp] (create the screen, user is using it, system asks which one to open). Ports that do not support it return unsupported.
     */
    suspend fun shareText(packageName: String, text: String): ActionResult = ActionResult.Failed("unsupported")

    /** Whether this port can share audio; when it cannot, the phone tools do not offer phone_share_audio. */
    val canShareAudio: Boolean get() = false

    /**
     * Share an audio clip from the workspace to [packageName] (ACTION_SEND + EXTRA_STREAM, content URI lets the other side read it), opening its share page on the Agent's screen;
     * it only opens, it does not send. Fails with cannot_share when the app has no page that receives audio shares; ports that do not support it return unsupported.
     */
    suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult = ActionResult.Failed("unsupported")
    /** Whether this port can share images (ACTION_SEND + EXTRA_STREAM); when it cannot, the phone tools do not offer phone_share_image. */
    val canShareImage: Boolean get() = false

    /**
     * Share an image from the workspace to [packageName] (ACTION_SEND + EXTRA_STREAM, content URI lets the other side read it), opening its share page on the Agent's screen;
     * it only opens, it does not send. Fails with cannot_share when the app has no page that receives image shares; ports that do not support it return unsupported.
     */
    suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult = ActionResult.Failed("unsupported")

    /** Whether this port can share video; when it cannot, the phone tools do not offer phone_share_video. */
    val canShareVideo: Boolean get() = false

    /**
     * Share a video from the workspace to [packageName] (ACTION_SEND + EXTRA_STREAM, content URI lets the other side read it), opening the share page on the Agent's screen;
     * it only opens, it does not send. Fails with cannot_share when the app has no page that receives video shares; ports that do not support it return unsupported.
     */
    suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult = ActionResult.Failed("unsupported")

    /**
     * Perform a system action through a standard Android interface (see [SystemAction]): first check whether an app handles it, and report not_supported if none does; otherwise hand it to the app on the Agent's screen
     * (create the screen on first use; do not open it when the user is using that app on the home screen). Ports that do not support it return unsupported.
     */
    suspend fun systemAction(action: SystemAction): SystemActionResult = SystemActionResult(ActionResult.Failed("unsupported"))

    /**
     * Write a batch of events at once through the Android calendar provider, without opening the calendar UI. The caller has fully validated all events;
     * when permission is missing, there is no writable calendar, or the write outcome is uncertain, the matching failure reason is returned and no other path is tried to rewrite.
     */
    suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult =
        SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))

    /**
     * Turn the wheel with ref [ref] (or an item in the wheel) to show [value]: done entirely inside the port (type it if possible, scroll by accessibility one notch at a time if possible,
     * otherwise drag by about one notch's height), reading back after every few steps. Ports that do not support it report unsupported.
     */
    suspend fun setWheel(ref: String, snapshotId: String, value: String): WheelOutcome =
        WheelOutcome(false, null, null, 0, "none", error = "unsupported")
    suspend fun waitStable(timeoutMs: Long): Boolean
    /**
     * Wait for the next UI change on this screen, up to [timeoutMs]; returns true if it came. Event-driven ports wake up on a UI event (accessibility event, page change);
     * ports that do not support it wait the full limit and return false, and the caller re-reads at intervals.
     */
    suspend fun awaitChange(timeoutMs: Long): Boolean { delay(timeoutMs.coerceAtLeast(0)); return false }
    /** Wait for an event-driven UI condition; condition: appear/disappear/activity/stable. */
    suspend fun waitFor(condition: String, value: String?, timeoutMs: Long): Boolean = false
    /** Listen to UI events of the virtual screen, or global notifications; subscribed only during the call. */
    suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? = null
    /** Keep collecting events over a period; a single subscription does not miss changes between two events. */
    suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> =
        listOfNotNull(nextEvent(kind, packageName, durationMs))
    /** Run a command directly through the shell helper held by the task. */
    suspend fun systemCommand(command: String): SystemCommandResult? = null
    suspend fun listApps(): List<Pair<String, String>> // package name, display name

    /** Apps also installed under another user on this phone (clone, work profile, etc.): package name -> names of those users. Empty when unknown or unsupported. */
    suspend fun otherProfiles(): Map<String, List<String>> = emptyMap()

    /** Other copies of apps that can be opened (installed under another user such as clone or work profile, rules in [AppCopies]); empty when unknown or unsupported. */
    suspend fun appCopies(): List<AppCopy> = emptyList()

    /**
     * What to do with this app when the task ends (see [AfterTaskMarks]): only record it, do nothing right now. Null for ports that have no end-of-task handling.
     */
    val afterTask: AfterTaskMarks? get() = null

    /** Screen diagnosis; null when the port does not support it, and the caller judges roughly from the element list. */
    suspend fun checkScreen(): ScreenCheck? = null

    /** Whether the current page is protected from screenshots by the system. */
    suspend fun isProtected(): Boolean = false

    /** The brightness grid the picture is shrunk to right now (used to judge action effects, see [FrameGrid.sample]); null when there is no picture or the port does not support it. Must be cheap: no image encoding. */
    suspend fun frameGrid(): FrameGrid? = null
}
