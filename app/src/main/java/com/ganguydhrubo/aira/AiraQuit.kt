package com.ganguydhrubo.aira

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.calls.CallStandbyRecoveryJob
import com.ganguydhrubo.aira.cap.sandbox.RuntimePreparer
import com.ganguydhrubo.aira.mcp.McpService
import com.ganguydhrubo.aira.sandbox.SandboxService
import com.ganguydhrubo.aira.settings.ChatGptSignInService
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.task.TaskService
import com.ganguydhrubo.aira.task.TriggerRuntime

/**
 * Fully quit Aira: when the user swipes the UI away or the process is reclaimed by the system, the accessibility service is still on, and the floating capsule and background tasks would stay on.
 * Here, when the user explicitly taps "Quit", a real quit is done:
 * note the quit flag ([FeatureFlags.quitRequested]), fold away the overlays, stop tasks, the computer connection and a few foreground services, clear notifications, and finally end the process.
 * The accessibility service itself is not turned off (that is the user's own system setting and is needed again the next time Aira is opened); when the system binds it again, the process stays quiet according to the quit flag,
 * does not draw the capsule, does not bring the computer connection back up and does not restore anything for the user, until the user opens Aira themselves ([resume]).
 */
object AiraQuit {
    private val handler = Handler(Looper.getMainLooper())
    private var exit: Runnable? = null

    /**
     * Quit from here. Pass the Activity when the UI is in the foreground (which also closes this screen); pass the application context from places with no UI such as the floating capsule.
     * First fold the capsule and stop services at once, then after [EXIT_DELAY_MS] clear notifications once more and end the process, leaving a little time for the wrap-up after services stop
     * (when the task service is destroyed it marks the run interrupted and closes the page left in the background).
     */
    fun quit(context: Context) {
        val app = context.applicationContext as AiraApp
        FeatureFlags.get(app).setQuitRequested(true)
        // The overlay hangs on the accessibility service and may still be alive before the process ends: tear it down on the spot, do not wait for the process
        runCatching { app.capsule.stopNow() }
        // First withdraw the system alarms and the long tasks in the process, then stop foreground services; when the system redelivers a start request to a service it also refuses to work by the quit flag
        runCatching { TriggerRuntime.suspendAlarms(app) }
        // The periodic check for incoming-call standby is withdrawn too; when Aira is reopened it is scheduled again under the original authorisation
        CallStandbyRecoveryJob.reconcile(app, authorized = false)
        runCatching { RuntimePreparer.stop(app) }
        // When proactive capability is on, notifications are no longer read: ask the system to unbind the listener, so the system does not bring the process back up for it
        runCatching { if (FeatureFlags.get(app).proactive()) app.proactive.pause() }
        runCatching { app.mcp.stopServer() }
        runCatching { app.chatGptSignIn.cancel() }
        runCatching { app.stopService(Intent(app, TaskService::class.java)) }
        runCatching { app.stopService(Intent(app, McpService::class.java)) }
        runCatching { app.stopService(Intent(app, SandboxService::class.java)) }
        runCatching { app.stopService(Intent(app, ChatGptSignInService::class.java)) }
        (context as? Activity)?.finishAndRemoveTask()
        runCatching { app.getSystemService(NotificationManager::class.java)?.cancelAll() }
        scheduleExit(app)
    }

    /**
     * The user opened Aira again: withdraw the quit that has not yet run, clear the quit flag, and let the capsule and the things skipped at start (cleanup of unfinished runs,
     * runtime preparation) go on as usual. This is also the path taken when the process has been ended and the system starts it again.
     */
    fun resume(context: Context) {
        exit?.let(handler::removeCallbacks)
        exit = null
        val app = context.applicationContext as AiraApp
        val flags = FeatureFlags.get(app)
        if (!flags.quitRequested()) return
        flags.setQuitRequested(false)
        app.capsule.resume()
        app.resumeAfterQuit()
    }

    private fun scheduleExit(app: AiraApp) {
        exit?.let(handler::removeCallbacks)
        val r = Runnable {
            exit = null
            // When the service stops it may send one more "task interrupted"; wait until it is all cleared before leaving
            app.getSystemService(NotificationManager::class.java)?.cancelAll()
            Process.killProcess(Process.myPid())
        }
        exit = r
        handler.postDelayed(r, EXIT_DELAY_MS)
    }

    /** Leave a little time for stopping services and writing the conversation; to the user it looks like a tap and out, with no noticeable pause. */
    private const val EXIT_DELAY_MS = 800L
}
