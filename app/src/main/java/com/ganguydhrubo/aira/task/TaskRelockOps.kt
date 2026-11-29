package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.i18n.tr
import android.app.Notification
import android.app.NotificationManager
import com.ganguydhrubo.aira.R
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import com.ganguydhrubo.aira.task.TaskService.Companion.ensureChannels
import com.ganguydhrubo.aira.task.TaskService.Companion.openApp
import com.ganguydhrubo.aira.task.TaskService.Companion.nextResultId
import com.ganguydhrubo.aira.task.TaskService.Companion.CHANNEL_ATTENTION
import com.ganguydhrubo.aira.task.TaskService.Companion.ID_RELOCK
import com.ganguydhrubo.aira.task.TaskService.Companion.RELOCK_IDLE_GRACE_MS
import com.ganguydhrubo.aira.task.TaskService.Companion.RELOCK_POLL_TRIES
import com.ganguydhrubo.aira.task.TaskService.Companion.RELOCK_POLL_MS
import com.ganguydhrubo.aira.task.TaskService.Companion.cancel

// Task service: unlock during a task and lock again after it ends
/** A task-driven unlock is complete: take the home screen interaction count right now as the baseline, and attach a standing reminder (see [startUnlockGuard]). */
internal fun TaskService.noteTaskUnlock() = taskRelock.unlocked(
    com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility.mainInteractionCount())

/**
 * Called when a task wraps up ([ignore] is the one wrapping up). If other tasks are still running or queued, wait; decide only when all have ended:
 * already locked -> settled; cannot lock (accessibility is not there, or a page is still left) -> warn; the user moved the home screen during the wait -> wait for a period of idle and then decide;
 * otherwise relock through a global action and poll until the system confirms, and if it is not confirmed twice, switch to a standing warning.
 */
internal suspend fun TaskService.finishTaskRelock(ignore: TaskRun? = null) = relockMutex.withLock {
    val keyguard = getSystemService(android.app.KeyguardManager::class.java)
    fun count() = com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility.mainInteractionCount()
    fun runsRemain() = center.runs().any { it !== ignore }
    fun accessibility() = com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility.instance.value
    fun decision() = taskRelock.decide(
        runsRemain = runsRemain(), locked = systemLockConfirmed(keyguard), interactions = count(),
        canLock = accessibility() != null && keeper.page.value == null,
    )
    var result = decision()
    if (result == TaskRelock.Decision.WAIT_IDLE) {
        val before = count()
        delay(RELOCK_IDLE_GRACE_MS)
        if (!taskRelock.acceptIdle(before, count())) { notifyRelockFailed(); return@withLock }
        result = decision()
    }
    when (result) {
        TaskRelock.Decision.NONE -> { clearUnlockGuardIfSafe(); return@withLock }
        TaskRelock.Decision.WAIT -> return@withLock
        TaskRelock.Decision.WARN, TaskRelock.Decision.WAIT_IDLE -> { notifyRelockFailed(); return@withLock }
        TaskRelock.Decision.LOCK -> Unit
    }
    repeat(2) {
        // A new task arrived in a retry gap, or the user moved the phone: this relock always gives way, and it is decided again
        when (decision()) {
            TaskRelock.Decision.NONE -> { clearUnlockGuardIfSafe(); return@withLock }
            TaskRelock.Decision.WAIT -> return@withLock
            TaskRelock.Decision.WARN, TaskRelock.Decision.WAIT_IDLE -> { notifyRelockFailed(); return@withLock }
            TaskRelock.Decision.LOCK -> Unit
        }
        val accepted = accessibility()?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) == true
        if (accepted) repeat(RELOCK_POLL_TRIES) {
            if (systemLockConfirmed(keyguard)) {
                taskRelock.confirmed()
                clearUnlockGuardIfSafe()
                return@withLock
            }
            delay(RELOCK_POLL_MS)
        }
    }
    notifyRelockFailed()
}

/** Locked in the system's sense: the lock screen is showing; for ones with a secure lock, the device layer must also be locked. */
internal fun TaskService.systemLockConfirmed(keyguard: android.app.KeyguardManager): Boolean =
    keyguard.isKeyguardLocked && (!keyguard.isKeyguardSecure || keyguard.isDeviceLocked)

/**
 * The standing reminder attached during the unlock: if the task is interrupted or the process is gone it stays in the notification shade, reminding the user to check the lock screen.
 * When the notification cannot be sent (permission, channel turned off) the relock duty cannot stand, so the caller does not unlock.
 */
internal fun TaskService.startUnlockGuard(): Boolean {
    ensureChannels(this)
    val manager = getSystemService(NotificationManager::class.java)
    val channel = manager.getNotificationChannel(CHANNEL_ATTENTION) ?: return false
    if (!manager.areNotificationsEnabled() || channel.importance == NotificationManager.IMPORTANCE_NONE) return false
    return runCatching {
        manager.notify(ID_RELOCK, Notification.Builder(this, CHANNEL_ATTENTION).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.relock_guard_title))
            .setContentText(tr(R.string.relock_guard_body))
            .setStyle(Notification.BigTextStyle().bigText(tr(R.string.relock_guard_body)))
            .setContentIntent(openApp()).setOngoing(true).build())
        true
    }.getOrDefault(false)
}

/** When no relock duty is attached, remove the standing reminder; if the duty is still attached (unlocked by another task) it must not be removed. */
internal fun TaskService.clearUnlockGuardIfSafe() {
    if (!taskRelock.hasPending()) runCatching { getSystemService(NotificationManager::class.java).cancel(ID_RELOCK) }
}

/** The relock could not be confirmed: the standing warning with the same ID takes over, so it is there all the time before the user sees it. */
internal fun TaskService.notifyRelockFailed() {
    ensureChannels(this)
    runCatching {
        getSystemService(NotificationManager::class.java).notify(ID_RELOCK,
            Notification.Builder(this, CHANNEL_ATTENTION).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(tr(R.string.relock_failed_title))
                .setContentText(tr(R.string.relock_failed_body))
                .setStyle(Notification.BigTextStyle().bigText(tr(R.string.relock_failed_body)))
                .setContentIntent(openApp()).setOngoing(true).build())
    }
}

/** After unlocking fails, turn to waiting for the user to unlock by hand: send a reminder that can be tapped back into the conversation ([status] is a status code with no credentials). */
internal fun TaskService.notifyUnlockRecoveryNeeded(conversationId: String, status: String) {
    ensureChannels(this)
    val safeStatus = status.takeIf { it.matches(Regex("[a-z_]{1,50}")) }.orEmpty()
    val message = tr(R.string.unlock_recovery_body) + if (safeStatus.isBlank()) "" else " ($safeStatus)"
    runCatching {
        getSystemService(NotificationManager::class.java).notify(nextResultId(),
            Notification.Builder(this, CHANNEL_ATTENTION).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(tr(R.string.unlock_recovery_title)).setContentText(message)
                .setStyle(Notification.BigTextStyle().bigText(message))
                .setContentIntent(openApp(conversationId)).setAutoCancel(true).build())
    }
}
