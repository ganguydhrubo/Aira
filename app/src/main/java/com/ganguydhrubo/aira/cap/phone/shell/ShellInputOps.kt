package com.ganguydhrubo.aira.cap.phone.shell

import android.annotation.SuppressLint
import android.util.Log
import android.view.InputEvent
import android.view.KeyEvent
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.TAG
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.INJECT_MODE_WAIT_FOR_FINISH
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.injectMode
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.sendPair

// Helper service: injecting key presses and touch onto a given display
internal inline fun ShellService.injectPair(down: InputEvent, up: InputEvent, displayId: Int, fallback: () -> Boolean): Boolean =
    sendPair({ inject(down, displayId) }, { inject(up, displayId) }, fallback)

/** Same as [injectPair], but targeted at the focused window owned by [targetUid], not going through the global input focus. */
internal inline fun ShellService.injectPairTo(down: InputEvent, up: InputEvent, displayId: Int, targetUid: Int, fallback: () -> Boolean): Boolean =
    sendPair({ injectTo(down, displayId, targetUid) }, { injectTo(up, displayId, targetUid) }, fallback)

@SuppressLint("PrivateApi")
internal fun ShellService.inject(event: InputEvent, displayId: Int, waitForFinish: Boolean = false): Boolean = try {
    event.javaClass.getMethod("setDisplayId", Int::class.java).invoke(event, displayId)
    val manager = inputManager()
    manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
        .invoke(manager, event, injectMode(event is KeyEvent, waitForFinish)) as Boolean
} catch (t: Throwable) {
    Log.w(TAG, "injectInputEvent failed", t)
    false
}

/**
 * Delivered only to the focused window owned by [targetUid], returning after it is handled; when focus is not there the system refuses and the event does not land in another window.
 * Uses the hidden overload `injectInputEvent(event, mode, targetUid)` from Android 13, and when this overload is absent nothing is injected.
 * A failure records only the exception type: the reason for a refusal contains no key, but this path inputs lock-screen credentials, so no extra information is left.
 */
@SuppressLint("PrivateApi")
internal fun ShellService.injectTo(event: InputEvent, displayId: Int, targetUid: Int): Boolean = try {
    event.javaClass.getMethod("setDisplayId", Int::class.java).invoke(event, displayId)
    val manager = inputManager()
    manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java, Int::class.java)
        .invoke(manager, event, INJECT_MODE_WAIT_FOR_FINISH, targetUid) as Boolean
} catch (t: Throwable) {
    Log.w(TAG, "targeted injectInputEvent failed: ${(t.cause ?: t).javaClass.simpleName}")
    false
}

/** From API 34 the injection entry is in InputManagerGlobal, earlier it is in InputManager. */
@SuppressLint("PrivateApi")
internal fun ShellService.inputManager(): Any = runCatching {
    Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)
}.getOrNull() ?: Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null)!!
