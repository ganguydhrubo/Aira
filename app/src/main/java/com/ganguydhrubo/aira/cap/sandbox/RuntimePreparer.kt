package com.ganguydhrubo.aira.cap.sandbox

import android.content.Context
import android.content.Intent
import android.util.Log
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxStatus
import com.ganguydhrubo.aira.sandbox.SandboxService
import com.ganguydhrubo.aira.settings.FeatureFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Prepares the runtime in the background: at app start, after an Aira upgrade, after a reset, and when a task needs it and it is not ready yet.
 * Invisible to the user, with only a low-priority neutral notification during preparation ([SandboxForeground]). Does not go online.
 */
object RuntimePreparer {
    private const val TAG = "RuntimePreparer"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null
    /** Preparation failed in this process: it is not retried automatically at app start, and is retried only when a task needs it (retryFailed of [ensure]). */
    @Volatile private var failed = false

    /** The preparation in progress; null if none. */
    val current: Job? get() = job?.takeIf { it.isActive }

    /** Starts if preparation is needed and returns this preparation (if already preparing it returns that one); null when not needed. */
    @Synchronized
    fun ensure(context: Context, retryFailed: Boolean = false): Job? {
        if (FeatureFlags.get(context).quitRequested()) return null
        current?.let { return it }
        val app = context.applicationContext
        val state = SandboxState.get(app)
        if (!needsWork(state.status.value, state.installedVersion, BundledRuntime.VERSION, skipBroken = failed && !retryFailed)) return null
        val j = scope.launch {
            try {
                RootfsInstaller.create(app).install { _, _ -> }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                Log.w(TAG, "runtime preparation failed", e)
            }
        }
        job = j
        // A foreground service keeps the process from being reclaimed during preparation and shows a neutral notification; in the background the system does not allow starting a foreground service, so it just prepares inside the process
        try {
            SandboxForeground.start(app)
        } catch (e: Exception) {
            Log.i(TAG, "preparing without the foreground notification: $e")
        }
        return j
    }

    /** Full exit: cancels unpacking and removes the preparation notification; the progress file is still kept by the installer under the atomic write rules, and preparation can start again next time it is opened. */
    @Synchronized
    fun stop(context: Context) {
        job?.cancel()
        job = null
        context.applicationContext.stopService(Intent(context.applicationContext, SandboxService::class.java))
    }

    /** Whether to prepare: not installed, an old version installed (Aira was upgraded), or an error occurred (unless [skipBroken]). Unsupported or in-progress ones are left alone. */
    internal fun needsWork(status: SandboxStatus, installed: String?, bundled: String, skipBroken: Boolean): Boolean = when (status) {
        is SandboxStatus.Unsupported, is SandboxStatus.Installing -> false
        is SandboxStatus.Ready -> installed != bundled
        SandboxStatus.NotInstalled -> true
        is SandboxStatus.Broken -> !skipBroken
    }
}
