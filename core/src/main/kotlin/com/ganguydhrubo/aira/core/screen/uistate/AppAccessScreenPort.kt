package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.device.access.AppAccessDenied
import com.ganguydhrubo.aira.core.device.access.AppAccessPolicy
import com.ganguydhrubo.aira.core.device.access.AppAccessState
import kotlinx.coroutines.delay

/**
 * App access boundary of the phone port: every [ScreenPort] member is written out explicitly here (no `by` delegation), so a member added to the port later cannot slip through unchecked;
 * a test checks this member by member.
 *
 * The ownership of the foreground window is checked once before and once after a read or action; opening by target (app, share, a link with a specified app) looks only at the target.
 * The window probe [packages] reads only ownership, collects no content, and creates no screen for the check. When the deny list is empty it does nothing extra.
 *
 * Fewer window queries: [snapshot] and [peek] check directly against the window ownership in the screen they read, without asking again; when a [windowToken] (a counter that changes whenever the windows change) is given,
 * a check that passed is reused as long as the windows did not change, the list did not change, and [CHECK_TTL_MS] was not exceeded (a screenshot right after the same read, frames of a preview).
 */
class AppAccessScreenPort(
    private val inner: ScreenPort,
    override val appAccess: AppAccessPolicy,
    private val packages: suspend () -> List<String?>,
    private val protectedUi: () -> Boolean = { false },
    private val ownPackage: String? = null,
    private val windowToken: (() -> Long)? = null,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : ScreenPort {
    /** Window counter, list version, whether Aira's own UI is being protected, and time of the last passed check. */
    private class Verified(val token: Long, val revision: Long, val guarded: Boolean, val at: Long)

    @Volatile private var verified: Verified? = null

    override suspend fun checkAppAccess() {
        val state = appAccess.current()
        if (!state.available) throw AppAccessDenied("app_access_unavailable", null)
        val guarded = protectedUi()
        if (state.blocked.isEmpty() && !guarded) return
        if (stillVerified(state, guarded)) return
        val token = windowToken?.invoke()
        verify(state, packages(), guarded, token)
    }

    private fun stillVerified(state: AppAccessState, guarded: Boolean): Boolean {
        val v = verified ?: return false
        val token = windowToken?.invoke() ?: return false
        return v.token == token && v.revision == state.revision && v.guarded == guarded && clock() - v.at <= CHECK_TTL_MS
    }

    /** Check the ownership of these [found] windows; if some cannot be attributed, ask the windows again after a short while. A pass is recorded for [stillVerified] to reuse. */
    private suspend fun verify(state: AppAccessState, found: List<String?>, guarded: Boolean, token: Long?) {
        verified = null
        var s = state
        var targets = found
        var t = token
        if (s.blocked.isNotEmpty() && targets.any { it.isNullOrBlank() }) {
            delay(RETRY_MS)
            t = windowToken?.invoke()
            targets = packages()
            s = appAccess.current()
        }
        if (!s.available) throw AppAccessDenied("app_access_unavailable", null)
        for (pkg in targets) {
            if (guarded && ownPackage != null && pkg == ownPackage) throw AppAccessDenied("app_access_protected", pkg)
            s.denial(pkg)?.let { throw it }
        }
        verified = t?.let { Verified(it, s.revision, guarded, clock()) }
    }

    /** Read one screen: what is read carries the window ownership, and the read is checked with it; when the port gives no windows, fall back to asking for windows. */
    private suspend fun observed(read: suspend () -> ScreenSnapshot): ScreenSnapshot {
        val state = appAccess.current()
        if (!state.available) throw AppAccessDenied("app_access_unavailable", null)
        val guarded = protectedUi()
        if (state.blocked.isEmpty() && !guarded) return read()
        // Take the counter first: if the windows changed during the read, the next call does not reuse
        val token = windowToken?.invoke()
        val snap = read()
        verify(appAccess.current(), snap.accessPackages() ?: packages(), guarded, token)
        return snap
    }

    private suspend fun <T> checked(body: suspend () -> T): T {
        checkAppAccess()
        val value = body()
        checkAppAccess()
        return value
    }

    private fun target(packageName: String) {
        appAccess.current().denial(packageName)?.let { throw it }
    }

    // ---------- Screen reading ----------
    override suspend fun snapshot() = observed { inner.snapshot() }
    override suspend fun peek() = observed { inner.peek() }
    override suspend fun screenshotPng() = checked { inner.screenshotPng() }
    override suspend fun readVisibleText() = checked { inner.readVisibleText() }
    override suspend fun frameGrid() = checked { inner.frameGrid() }
    override suspend fun isProtected() = checked { inner.isProtected() }
    override suspend fun checkScreen() = checked { inner.checkScreen() }

    // ---------- Actions on the current screen ----------
    override suspend fun tapRef(ref: String, snapshotId: String) = checked { inner.tapRef(ref, snapshotId) }
    override suspend fun tapXY(x: Int, y: Int) = checked { inner.tapXY(x, y) }
    override suspend fun doubleTapRef(ref: String, snapshotId: String) = checked { inner.doubleTapRef(ref, snapshotId) }
    override suspend fun doubleTapXY(x: Int, y: Int) = checked { inner.doubleTapXY(x, y) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = checked { inner.typeText(ref, snapshotId, text) }
    override suspend fun clearText(ref: String?, snapshotId: String?) = checked { inner.clearText(ref, snapshotId) }
    override suspend fun typeAt(x: Int, y: Int, text: String) = checked { inner.typeAt(x, y, text) }
    override suspend fun clearAt(x: Int, y: Int) = checked { inner.clearAt(x, y) }
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = checked { inner.scroll(ref, snapshotId, down) }
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = checked { inner.swipe(x1, y1, x2, y2, durationMs) }
    override suspend fun idleScroll(fraction: Double) = checked { inner.idleScroll(fraction) }
    override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long) = checked { inner.gesture(paths, durationMs) }
    override suspend fun back() = checked { inner.back() }
    override suspend fun pressKey(keyCode: Int) = checked { inner.pressKey(keyCode) }
    override suspend fun setWheel(ref: String, snapshotId: String, value: String) = checked { inner.setWheel(ref, snapshotId, value) }

    // ---------- Waiting and events ----------
    override suspend fun waitStable(timeoutMs: Long) = checked { inner.waitStable(timeoutMs) }
    override suspend fun awaitChange(timeoutMs: Long) = checked { inner.awaitChange(timeoutMs) }
    override suspend fun waitFor(condition: String, value: String?, timeoutMs: Long) = checked { inner.waitFor(condition, value, timeoutMs) }
    override suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long) = checked { inner.nextEvent(kind, packageName, timeoutMs) }
    override suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int) =
        checked { inner.watchEvents(kind, packageName, durationMs, maxEvents) }

    // ---------- Opening by target: may leave a restricted app, looks only at the target ----------
    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
        target(packageName)
        return inner.openApp(packageName, cold)
    }

    override suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean): ActionResult {
        target(packageName)
        return inner.openAppCopy(packageName, userId, cold)
    }

    override suspend fun shareText(packageName: String, text: String): ActionResult {
        target(packageName)
        return inner.shareText(packageName, text)
    }

    /** Whether audio can be shared depends only on whether the inner port implements it, without touching the UI; the real share is checked against the list by target app. */
    override val canShareAudio: Boolean get() = inner.canShareAudio

    override suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult {
        target(packageName)
        return inner.shareAudio(packageName, path, text)
    }

    /** Whether images can be shared depends only on whether the inner port implements it, without touching the UI; the real share is checked against the list by target app. */
    override val canShareImage: Boolean get() = inner.canShareImage

    override suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult {
        target(packageName)
        return inner.shareImage(packageName, path, text)
    }

    /** Video sharing is like images: only whether it is implemented, without touching the UI. */
    override val canShareVideo: Boolean get() = inner.canShareVideo

    override suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult {
        target(packageName)
        return inner.shareVideo(packageName, path, text)
    }

    /** Where an app is specified it is checked here; where none is specified the port picks the app to take over by the list (only the port knows who opens it). */
    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult {
        packageName?.let(::target)
        return inner.openLink(action, uri, packageName)
    }

    /** Only waits on the usage registration and does not read the screen; the target is checked first as when opening, and a restricted app need not wait and is refused on the spot. */
    override suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait {
        target(packageName)
        return inner.awaitAppFree(packageName, userId, timeoutMs)
    }

    /** The app taking over is picked by the port by the list (only the port knows who takes over); the foreground after it is done is checked as usual by the execution entry. */
    override suspend fun systemAction(action: SystemAction) = inner.systemAction(action)

    // ---------- Not touching any app UI: passed through as is ----------
    override suspend fun systemCommand(command: String) = inner.systemCommand(command)
    override suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>) = inner.bulkCalendarInsert(events)
    override suspend fun listApps() = inner.listApps()
    override suspend fun otherProfiles() = inner.otherProfiles()
    override suspend fun appCopies() = inner.appCopies()
    override val afterTask: AfterTaskMarks? get() = inner.afterTask

    companion object {
        /** When some window cannot be attributed, how long before asking again (a newly opened window takes a moment to be readable). */
        const val RETRY_MS = 100L

        /** How long a check result is reused at most when the windows did not change; covers the short gap when window events arrive late. */
        const val CHECK_TTL_MS = 1_000L
    }
}

/**
 * Ownership of the app windows in this screen, same rules as the port's window probe: if there are app windows, their package names (null for those whose root node cannot be read);
 * when there is no app window, the recognised foreground app, and if there is none, an empty screen (empty list). Null when the port gives no window hierarchy (web, test port), and the caller asks separately.
 */
internal fun ScreenSnapshot.accessPackages(): List<String?>? {
    val apps = windows.filter { it.type == "application" }
    if (apps.isNotEmpty()) return apps.map { it.packageName }
    if (hasWindow) return null
    return listOfNotNull(unreadableApp)
}
