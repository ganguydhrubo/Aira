package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.core.cap.phone.AppPacePlan
import com.ganguydhrubo.aira.core.device.shell.AccessibilityRepair
import com.ganguydhrubo.aira.core.device.shell.HelperRestart
import com.ganguydhrubo.aira.settings.ui.StatusCopy
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.util.DisplayMetrics
import android.os.RemoteException
import android.util.Log
import com.ganguydhrubo.aira.cap.phone.a11y.AndroidScreen
import com.ganguydhrubo.aira.cap.phone.a11y.AppCopyReader
import com.ganguydhrubo.aira.cap.phone.a11y.CalendarBulkWriter
import com.ganguydhrubo.aira.cap.phone.a11y.LazyPhoneScreen
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.cap.phone.a11y.PhoneUnavailable
import com.ganguydhrubo.aira.cap.phone.a11y.launchableApps
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.device.access.AppAccessDenied
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.safety.gate.TargetAppRestoreFailed
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.cap.phone.display.AgentDisplay
import com.ganguydhrubo.aira.cap.phone.display.LazyAgentDisplay
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.Prerequisites
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.ganguydhrubo.aira.core.cap.web.WEB
import com.ganguydhrubo.aira.task.TaskRun.Companion.SHELL_WAIT_MS
import com.ganguydhrubo.aira.task.TaskRun.Companion.DISPLAY_RETRY_MS
import com.ganguydhrubo.aira.task.TaskRun.Companion.WAITING_DISPLAY
import com.ganguydhrubo.aira.task.TaskRun.Companion.A11Y_WAIT_MS
import com.ganguydhrubo.aira.task.TaskRun.Companion.NO_PHONE_HELPER
import com.ganguydhrubo.aira.task.TaskRun.Companion.NO_PHONE_HELPER_USB
import com.ganguydhrubo.aira.task.TaskRun.Companion.NO_PHONE_HELPER_SHIZUKU
import com.ganguydhrubo.aira.task.TaskRun.Companion.TAG

// Run assembly: connect the phone, prepare the phone port, lock-screen gate
internal suspend fun TaskRun.assemblePhone(a: RunAssembly): RunPhone {
    var watcher by a::watcher
    var afterTask by a::afterTask
    var accessGuard by a::accessGuard
    var smsPrivacy by a::smsPrivacy
    val appAccess = (service.application as AiraApp).appAccess
    val metrics = phoneRuntime.mainScreenMetrics()
    // Pace of operating inside apps (Settings > task running; apps not overridden follow the global one; evaluation and real-device acceptance override it via hooks,
    // and when a hook sets a tier the per-app override does not take part, because evaluation wants determinism)
    val hooked = env.evalHooks.operatingPace
    val pace = AppPacePlan(hooked ?: FeatureFlags.get(service).operatingPace(), if (hooked == null) FeatureFlags.get(service).appPaceOverrides() else emptyMap())
    // Whether the helper is connected; before the phone is connected it counts as connected (web and sandbox steps do not look at it)
    val shellUp = MutableStateFlow(true)
    val states = DeviceStateWatcher(service) { id -> phone?.shell?.topTaskId(id) ?: -1 }.also { watcher = it }

    val phoneScreen = LazyPhoneScreen(metrics.widthPixels, metrics.heightPixels,
        listApps = { withContext(Dispatchers.IO) { launchableApps(service.packageManager, service.packageName) } },
        // An app in another user must ask the built-in helper: only ask when the helper is already connected, do not connect for it
        appCopies = {
            phoneServices.hub.shell.value?.let { s ->
                withContext(Dispatchers.IO) { runCatching { AppCopyReader.read(s, launchableApps(service.packageManager, service.packageName)) }.getOrNull() }
            }.orEmpty()
        },
        // shareWorkspaceAudio is always supplied to AndroidScreen above, so this capability check stays lazy.
        canShareAudio = true,
        calendarBulkWriter = { events ->
            withContext(Dispatchers.IO) { CalendarBulkWriter.insert(service, events) }
        },
    ) { connectPhone(a, appAccess, metrics, pace, shellUp, states) }
    val accessedPhone = com.ganguydhrubo.aira.core.screen.uistate.AppAccessScreenPort(
        phoneScreen, appAccess,
        packages = { phone?.screen?.accessPackages().orEmpty() },
        protectedUi = { appAccess.sensitiveUi }, ownPackage = service.packageName,
        windowToken = { ScreenAccessibility.windowGeneration() },
    ).also { accessGuard = it }
    val privatePhone = com.ganguydhrubo.aira.core.cap.phone.sms.SmsPrivateScreen(accessedPhone).also { smsPrivacy = it }
    afterTask = phoneScreen.afterTask
    return RunPhone(appAccess, metrics, pace, shellUp, states, phoneScreen, accessedPhone, privatePhone)
}

/** Connect the phone: connect the built-in helper, wait for accessibility, get the virtual screen ready (built only at the first launch_app); if any one is missing, report phone_unavailable. */
internal suspend fun TaskRun.connectPhone(a: RunAssembly, appAccess: com.ganguydhrubo.aira.settings.AppAccessStore, metrics: DisplayMetrics, pace: AppPacePlan, shellUp: MutableStateFlow<Boolean>, states: DeviceStateWatcher): AndroidScreen {
    var connection by a::connection
    var mute by a::mute
    var shellDeath by a::shellDeath
    var shellBinder by a::shellBinder
    var dispatcher by a::dispatcher
    val resources = a.resources
    val side = a.side
    // The version requirement belongs only to phone operation; an older system can still chat and use the web and the sandbox, and should not be guided to pair a helper it does not support.
    if (Build.VERSION.SDK_INT < Prerequisites.MIN_SDK) throw PhoneUnavailable(TaskService.TOO_OLD)
    val conn = connection ?: phoneServices.sharedShell.acquire().also { connection = it }
    val shell = withTimeoutOrNull(SHELL_WAIT_MS) { conn.shell.filterNotNull().first() }
        ?: run {
            phoneServices.setupPrompt.request(conversationId, runState.runId.value)
            // A helper that was started only with USB commands has stopped: say honestly that the command must be run again, and do not send the person looking for wireless debugging
            throw PhoneUnavailable(
                when (phoneServices.shellControl.restart) {
                    HelperRestart.UsbCommand -> NO_PHONE_HELPER_USB
                    HelperRestart.Shizuku -> NO_PHONE_HELPER_SHIZUKU
                    HelperRestart.Wireless, HelperRestart.None -> NO_PHONE_HELPER
                },
            )
        }
    // When the service is stuck at "on but not running" and is restarting automatically, wait a little longer; if it recovers carry on, if it gives up report the error as usual
    val a11y = AccessibilityRepair.awaitService(ScreenAccessibility.instance, phoneServices.recovery.accessibilityRepair.phase, A11Y_WAIT_MS)
        ?: throw PhoneUnavailable(StatusCopy.accessibilityUnavailable(phoneServices.recovery.accessibility.value.enabled))
    recovery.beginRun(shell, key)
    // Only tasks that have used the phone follow the shell's life or death: when the shell is gone, the virtual screen and the apps on it are gone too
    shellDeath = IBinder.DeathRecipient {
        shellDied = true
        val running = loop
        if (running != null) running.cancel() else job?.cancel()
    }.also { shell.asBinder().linkToDeath(it, 0) }
    shellBinder = shell.asBinder()
    side.launch { conn.shell.map { it != null }.collect { shellUp.value = it } }
    val agentDisplay = LazyAgentDisplay(metrics.widthPixels, metrics.heightPixels, sizeOf = { it.width to it.height }) {
        suspend fun create() = resources.acquire(Dispatchers.IO, AgentDisplay::release) { AgentDisplay(shell, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, service.getSystemService(DisplayManager::class.java)) }
        try {
            create()
        } catch (e: Exception) {
            if (e is CancellationException || e !is IllegalStateException && e !is RemoteException) throw e
            if (!parallel || !service.otherRunHasDisplay(this@connectPhone)) throw e
            // The shell cannot build a second screen: no more parallel runs during this run; this task is queued behind, and builds the screen after the other tasks' screens are all released
            service.taskState.markSecondDisplayFailed()
            publish(TaskState.Held(GateReason.queued(WAITING_DISPLAY)))
            while (service.otherRunHasDisplay(this@connectPhone)) delay(DISPLAY_RETRY_MS)
            create()
        }.also { d ->
            activePhoneDisplay = d
            runState._displayId.value = d.displayId
            runState._pipInput.value = PipInputImpl(shell, d)
            side.launch {
                combine(d.frames, runState._appShown.flow) { frame, shown -> frame to shown }.collect { (frame, shown) ->
                    if (dispatcher?.surface != WEB) {
                        val allowed = frame.takeIf { a.previewAllowed() }
                        if (dispatcher?.surface != WEB) {
                            runState._frames.value = allowed
                            runState._phoneFrames.value = allowed.takeIf { shown }
                        }
                    }
                }
            }
            side.launch {
                appAccess.state.collect {
                    if (dispatcher?.surface != WEB && !a.previewAllowed()) {
                        runState._frames.value = null
                        runState._phoneFrames.value = null
                    }
                }
            }
        }
    }
    val audio = recovery.audioMute(shell, key).also { mute = it }
    val muter = phoneRuntime.appMuter(shell, audio)
    // Names in the occupancy registry: the copy in another user occupies separately and does not block the original copy; whether the occupying task still uses it is asked of the built-in helper
    fun claimKey(pkg: String, user: Int?) = if (user == null) pkg else "$pkg@$user"
    fun stillUsed(pkg: String, user: Int?): () -> Boolean = {
        runCatching { if (user == null) shell.displayOfPackage(pkg) else shell.displayOfPackageInUser(pkg, user) }.getOrDefault(-1) >= 0
    }
    val screen = AndroidScreen(
        a11y, shell, agentDisplay, { recovery.markClipHeld(it) },
        clipLock = service.clipLock, checkOtherTasks = parallel,
        reserve = { pkg -> service.reservePackage(pkg, key, stillUsed(pkg, null)) },
        reserveCopy = { pkg, user -> service.reservePackage(claimKey(pkg, user), key, stillUsed(pkg, user)) },
        appFree = { pkg, user -> service.packageFree(claimKey(pkg, user), key, stillUsed(pkg, user)) },
        // The model asked to wait: while waiting the UI says "Waiting for another task to finish with an app" (still working, does not count as needing you), and when done it puts the original line back
        awaitApp = { pkg, user, timeoutMs, free ->
            phoneRuntime.waitingForApp(ConfirmationNotifier.appLabel(service, pkg)) { service.awaitPackage(claimKey(pkg, user), key, timeoutMs, free) }
        },
        clipSaved = { original, ours -> recovery.saveClip(original, ours) },
        handedOver = { handoverRef?.handedOver == true },
        // Typing comes out in pieces; apps that limit browsing speed (human-like/override in settings) are typed more slowly
        typing = { pkg -> pace.of(pkg).typing() },
        // Muted before launch, so even the first few seconds are silent; restored if the launch is refused
        beforeOpen = muter::beforeOpen,
        notOpened = muter::notOpened,
        appAccess = appAccess,
        shareAudioFile = { path -> phoneRuntime.shareWorkspaceAudio(path) },
        shareImageFile = { path -> shareWorkspaceImage(path) },
        shareVideoFile = { path -> shareWorkspaceVideo(path) },
    )
    val side0 = PhoneSide(shell, a11y, screen, agentDisplay, muter)
    phone = side0
    phoneRuntime.watchTarget(side0, states)
    return screen
}

    // After moving back to the virtual screen, wait for the window to appear so the Agent can read the screen next
    internal suspend fun TaskRun.moveTask(taskId: Int, to: Int): Boolean {
        val p = phone ?: return false
        val moved = withContext(Dispatchers.IO) { runCatching { p.shell.moveTask(taskId, to) }.getOrDefault(false) }
        if (moved && to == p.display.current?.displayId) p.screen.awaitContent()
        return moved
    }
    // The app being moved back was already on the virtual screen, so the screen must already be built; with no screen there is nothing to move back
    internal suspend fun TaskRun.moveBackToAgent(taskId: Int): Boolean {
        val id = phone?.display?.current?.displayId ?: return false
        return moveTask(taskId, id)
    }

internal suspend fun TaskRun.moveBackTarget(ph: RunPhone, fromMainOnly: Boolean = false): Boolean {
    val p = phone ?: return false
    val displayId = p.display.current?.displayId ?: return false
    val target = p.screen.target.value ?: return true
    return try {
        withContext(Dispatchers.IO) {
            restoreTargetApp(p.screen._target, p.shell, displayId, fromMainOnly, ::moveBackToAgent) { app ->
                try {
                    if (app.userId >= 0) ph.accessedPhone.openAppCopy(app.packageName, app.userId, cold = false)
                    else ph.accessedPhone.openApp(app.packageName, cold = false)
                } catch (e: AppAccessDenied) {
                    ActionResult.Failed(e.code)
                }
            }
        }
    } catch (_: DeadObjectException) {
        false
    } catch (_: RemoteException) {
        throw TargetAppRestoreFailed(target.packageName, "Couldn't check the current task for ${target.packageName}.")
    }
}

internal suspend fun TaskRun.assembleGate(ph: RunPhone): TaskGate {
    val shellUp = ph.shellUp
    val states = ph.states
    val app = service.application as AiraApp
    // UI tasks follow this device's switch (the check is redone each time); scheduled tasks need either the remote or the local switch.
    val unlockAuthorized = taskUnlockAuthorization(provenance.origin, channelPeer,
        localUnlockEnabled = { app.deviceAccess.settings.localEnabled })
    // Local tasks (UI/scheduled) use the local routing when the local switch is on; remote sources always use remote routing
    fun useLocalUnlock() = (provenance.origin == RunOrigin.Ui || provenance.origin == RunOrigin.Trigger) &&
        app.deviceAccess.settings.localEnabled
    var unlockWasLocal = false
    val taskGate = TaskGate(states.locked, shellUp,
        refreshLocked = states::refresh,
        unattendedUnlock = unlockAuthorized?.let { authorized ->
            {
                // Locking back uses accessibility's global action and the guard uses notifications; with neither, the duty to "lock back" cannot stand, so do not unlock.
                // After the screen has been off all night the accessibility service may be disconnecting and reconnecting or auto-repairing: use the same bounded wait as when connecting the phone, and if it does not come, do not unlock as before
                if (AccessibilityRepair.awaitService(ScreenAccessibility.instance,
                        phoneServices.recovery.accessibilityRepair.phase, A11Y_WAIT_MS) == null) {
                    states.refresh()
                    "accessibility_unavailable"
                } else if (!service.startUnlockGuard()) {
                    states.refresh()
                    "notification_unavailable"
                } else {
                    unlockWasLocal = useLocalUnlock()
                    val result = try {
                        if (unlockWasLocal) app.deviceAccess.access.unlockLocal(authorized)
                        else app.deviceAccess.access.unlock(authorized)
                    } catch (e: CancellationException) {
                        // After cancel the system may still complete input already injected: switch to a standing warning to remind the user to check the lock screen
                        service.notifyRelockFailed()
                        throw e
                    } catch (e: Exception) {
                        service.notifyRelockFailed()
                        throw e
                    }
                    // Only attach the duty to lock back once it really unlocked; if it was not locked to begin with (the user is using it), remove the guard just attached
                    if (result.performedUnlock) service.noteTaskUnlock() else service.clearUnlockGuardIfSafe()
                    states.refresh()
                    Log.i(TAG, "${provenance.origin} unlock finished: ${result.status}")
                    result.status
                }
            }
        },
        // A task with local authorization (authorization stored on this device) is not killed when unlocking fails: it turns to waiting for the user to unlock by hand
        recoverUnlockFailure = { unlockAuthorized != null },
        onRecoveryFailure = { status -> service.notifyUnlockRecoveryNeeded(conversationId, status) },
        unlockFailureMessage = {
            tr(when {
                // UI tasks have only the local routing; scheduled tasks give guidance by the routing actually used this time
                provenance.origin == RunOrigin.Ui || unlockWasLocal -> R.string.device_local_unlock_failed
                else -> R.string.trigger_unlock_failed
            })
        },
    ) {
        moveBackTarget(ph)
    }
    gate = taskGate
    return taskGate
}
