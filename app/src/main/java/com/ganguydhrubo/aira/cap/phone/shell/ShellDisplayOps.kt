package com.ganguydhrubo.aira.cap.phone.shell

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.TAG
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.TASK_INFO
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.FLAG_OWN_DISPLAY_GROUP
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.displayFlags
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.IME_POLICY

// Helper service: virtual display creation, keeping the screen awake, orientation sync and window mode
internal fun ShellService.createVirtualDisplay(surface: Surface, width: Int, height: Int, dpi: Int, trusted: Boolean): Int {
    val flags = displayFlags(Build.VERSION.SDK_INT, trusted)
    val vd = displayManager.createVirtualDisplay("aira-agent", width, height, dpi, surface, flags)
    val id = vd.display.displayId
    synchronized(displays) { displays[id] = vd }
    setFullscreenWindowingMode(id)
    ensureOrientationWatch()
    setImePolicy(id)
    if (DisplayAwake.needed(flags, FLAG_OWN_DISPLAY_GROUP, displayGroup(id))) awake.start(id)
    return id
}

internal fun ShellService.pokeDisplay(displayId: Int): Boolean {
    val (power, method) = userActivity ?: return false
    return try {
        method.invoke(power, displayId, SystemClock.uptimeMillis(), DisplayAwake.EVENT_TOUCH, 0)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "userActivity failed, display keep-awake off", t)
        false
    }
}

/** The display group this display is in (DisplayInfo.displayGroupId, a hidden field); null if unreadable. */
@SuppressLint("PrivateApi")
internal fun ShellService.displayGroup(displayId: Int): Int? = runCatching {
    val global = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null)!!
    val info = global.javaClass.getMethod("getDisplayInfo", Int::class.java).invoke(global, displayId)!!
    info.javaClass.getField("displayGroupId").getInt(info)
}.getOrNull()

/** Launches only onto the virtual display this service built itself, so even if the caller passes a wrong display id (such as the main screen) the user is not disturbed. */
internal fun ShellService.ownDisplay(displayId: Int): Boolean = synchronized(displays) { displayId in displays }

/**
 * STEAL_TOP_FOCUS_DISABLED keeps the main screen's focus, but some systems then no longer honour the rotation requests of background Activities.
 * When there is an Aira display an orientation listener is opened, correcting only the orientation of this display and keeping the original focus isolation.
 * The listener is built outside the lock (registration goes through binder); when two display builds arrive at once only one is kept and the extra is closed.
 */
internal fun ShellService.ensureOrientationWatch() {
    if (Build.VERSION.SDK_INT < 34 || synchronized(displays) { orientationWatch != null }) return
    val watch = runCatching {
        DisplayOrientationWatch(
            taskManager,
            active = { synchronized(displays) { displays.isNotEmpty() } },
            onRequestedOrientation = { taskId, orientation -> requestedOrientations[taskId] = orientation },
            onTaskRemoved = { taskId -> requestedOrientations.remove(taskId) },
            sync = ::syncDisplayOrientations,
        )
    }.onFailure { Log.w(TAG, "display orientation watcher unavailable", it) }.getOrNull() ?: return
    val spare = synchronized(displays) {
        if (orientationWatch == null && displays.isNotEmpty()) { orientationWatch = watch; null } else watch
    }
    spare?.close()
}

/**
 * Corrects the display orientation by the app window ratio of the top task on each display. Only a snapshot of the displays is taken inside the lock;
 * querying tasks, reading fields, freezeDisplayRotation and the fallback `wm` command are all outside the lock, and do not block display building, releasing or launching.
 */
@SuppressLint("PrivateApi")
internal fun ShellService.syncDisplayOrientations() {
    val ours = synchronized(displays) { displays.toMap() }
    if (ours.isEmpty()) return
    val top = allTasks().groupBy { TASK_INFO.getField("displayId").getInt(it) }
    for ((id, vd) in ours) runCatching {
        val task = top[id]?.firstOrNull() ?: return@runCatching
        val taskId = TASK_INFO.getField("taskId").getInt(task)
        val compat = runCatching { TASK_INFO.getField("appCompatTaskInfo").get(task) }.getOrNull() ?: task
        val cls = compat.javaClass
        // From Android 15 there is also an explicit letterbox flag; on 14 the width and height are filled only in some letterbox modes.
        if (runCatching { cls.getField("topActivityBoundsLetterboxed").getBoolean(compat) }.getOrDefault(true).not()) return@runCatching
        val width = runCatching { cls.getField("topActivityLetterboxWidth").getInt(compat) }.getOrDefault(0)
        val height = runCatching { cls.getField("topActivityLetterboxHeight").getInt(compat) }.getOrDefault(0)
        val display = vd.display
        val mode = display.mode
        val rotation = DisplayOrientation.rotation(
            mode.physicalWidth, mode.physicalHeight, display.rotation, width, height,
            requestedOrientations[taskId] ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
        ) ?: return@runCatching
        // After the snapshot this display may already have been released
        if (!ownDisplay(id)) return@runCatching
        val ok = runCatching {
            val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
            val method = wm.javaClass.methods.first { it.name == "freezeDisplayRotation" }
            if (method.parameterTypes.size == 3) method.invoke(wm, id, rotation, "aira") else method.invoke(wm, id, rotation)
        }.isSuccess
        if (!ok) exec("wm", "user-rotation", "-d", "$id", "lock", "$rotation")
    }.onFailure { Log.w(TAG, "orientation sync failed on display $id", it) }
}

/**
 * Sets only the Aira display just built, and does not change the main screen. Some systems set a newly built external/virtual display to freeform by default,
 * so apps shrink into a small window, and accessibility coordinates are also affected by window scaling. After building the display and before launching any page fullscreen mode is used explicitly,
 * and later app launches, page jumps and tasks moved back from the main screen all follow this display's policy.
 */
@SuppressLint("PrivateApi")
internal fun ShellService.setFullscreenWindowingMode(displayId: Int) {
    runCatching {
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
        // WindowConfiguration.WINDOWING_MODE_FULLSCREEN = 1 (a hidden constant)
        wm.javaClass.getMethod("setWindowingMode", Int::class.java, Int::class.java).invoke(wm, displayId, 1)
    }.onFailure {
        Log.w(TAG, "setWindowingMode failed, falling back to wm", it)
        if (exec("wm", "set-display-windowing-mode", "-d", "$displayId", "1") != 0) {
            Log.w(TAG, "could not set fullscreen windowing mode on display $displayId")
        }
    }
}

/** IWindowManager.setDisplayImePolicy: the input method does not pop onto the user's main screen. Which policy to pick: see IME_POLICY. */
@SuppressLint("PrivateApi")
internal fun ShellService.setImePolicy(displayId: Int) {
    runCatching {
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
        wm.javaClass.getMethod("setDisplayImePolicy", Int::class.java, Int::class.java).invoke(wm, displayId, IME_POLICY)
    }.onFailure { Log.w(TAG, "setDisplayImePolicy failed", it) }
}
