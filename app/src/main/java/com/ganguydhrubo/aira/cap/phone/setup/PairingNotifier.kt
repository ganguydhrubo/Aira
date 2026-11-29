package com.ganguydhrubo.aira.cap.phone.setup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellFix
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.core.device.shell.PairingChannelHealth
import com.ganguydhrubo.aira.core.device.shell.PairingDiscovery
import com.ganguydhrubo.aira.core.device.shell.PhoneSetupFlow
import com.ganguydhrubo.aira.ui.MainActivity
import com.ganguydhrubo.aira.settings.ui.PhoneSetupCopy
import com.ganguydhrubo.aira.setup.PairingCodeReceiver

/** What the pairing notification should show now. */
sealed interface PairingNotice {
    /**
     * "Enter pairing code" with an input field; [error] is why the last attempt did not succeed and what to do, and the input field stays anyway.
     * When [quiet] is true it is only put in the notification shade without sound or pop-up: prepared in advance while the pairing window has not been found yet (see [of]).
     */
    data class EnterCode(val port: Int?, val error: String? = null, val quiet: Boolean = false) : PairingNotice
    data object Working : PairingNotice
    data object Done : PairingNotice
    /** Could not connect after pairing: go back to Aira to see what to do. */
    data class Problem(val title: String) : PairingNotice

    companion object {
        /**
         * Used only while the user is pairing ([PairingCoordinator] is open). The input field pops up only once the pairing window is found;
         * while still searching, one is quietly placed in the notification shade first (without a port, to be looked up at pairing time): the system may freeze the background Aira after switching to system settings,
         * and sending only when the window is found would then fail, and the user pulling down the notification shade must be able to find it;
         * failures in the pairing stage (wrong code, expired, window closed) stay in the notification to be re-entered; failures that need re-pairing (pairing invalid) also get the input field once the pairing window is found,
         * the same as the accessibility code reading recognises (PairingScreen.attempt), likewise prepared quietly while still searching; other failures ask the user to go back to Aira.
         */
        fun of(status: BuiltinShellStatus, discovery: PairingDiscovery): PairingNotice? {
            val port = (discovery as? PairingDiscovery.Found)?.port
            return when (status) {
                BuiltinShellStatus.Running -> Done
                BuiltinShellStatus.Connecting -> Working
                // The user paused Aira: no pairing code notification is shown.
                BuiltinShellStatus.Paused -> null
                is BuiltinShellStatus.Failed -> when {
                    status.reason.duringPairing -> EnterCode(port, PhoneSetupCopy.notifyRetry(status.reason))
                    status.fix == BuiltinShellFix.RePair && port != null -> EnterCode(port)
                    status.fix == BuiltinShellFix.RePair && discovery == PairingDiscovery.Searching -> EnterCode(null, quiet = true)
                    else -> Problem(PhoneSetupCopy.failure(status.reason).title)
                }
                BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff -> when (discovery) {
                    is PairingDiscovery.Found -> EnterCode(discovery.port)
                    PairingDiscovery.Searching -> EnterCode(null, quiet = true)
                    PairingDiscovery.Idle -> null
                }
            }
        }

        /** While accessibility is reading the pairing code, the code-entry notification pops up this much later, by which time pairing has mostly succeeded and it does not disturb. */
        const val AUTO_READ_GRACE_MS = 5_000L
        /** When nobody enters after the code-entry notification pops up, it pops up again after each of these intervals in turn; at most [MAX_REALERTS] times, so it does not spam. */
        val REALERT_MS = listOf(8_000L, 20_000L, 40_000L)
        val MAX_REALERTS = REALERT_MS.size

        /** How long to wait before sending [notice]. When accessibility is off it pops up as soon as the pairing window is found, without waiting; the quietly prepared one does not wait either (it must go out before the process is frozen). */
        fun delayBefore(notice: PairingNotice, autoRead: Boolean): Long =
            if (notice is EnterCode && autoRead && !notice.quiet) AUTO_READ_GRACE_MS else 0L

        /** After having reminded [sent] times, how long until the next one; null means no more reminders. */
        fun realertAfter(notice: PairingNotice, sent: Int): Long? = if (notice is EnterCode && !notice.quiet) REALERT_MS.getOrNull(sent) else null

        /**
         * One calculation when [PairingCoordinator] updates the notification following the status: which one to show now, and whether to stop following after showing it.
         * After a code is entered and before pairing starts ([submitted]) it is always "pairing in progress" and does not end then (the same when the helper was already running, since the status changes again after pairing starts);
         * during "re-pairing" the old running state does not count as paired ([PhoneSetupFlow.effectiveStatus]), and it ends only when the helper is running and not re-pairing.
         */
        fun follow(
            status: BuiltinShellStatus,
            discovery: PairingDiscovery,
            repairing: Boolean,
            submitted: Boolean,
            paused: Boolean = false,
        ): Pair<PairingNotice?, Boolean> =
            if (paused) null to true
            else if (submitted) Working to false
            else of(PhoneSetupFlow.effectiveStatus(status, repairing), discovery) to (status == BuiltinShellStatus.Running && !repairing)
    }
}

/** An existing pairing channel in the system; [userSet] means the user changed its importance themselves. */
data class ChannelSnapshot(val id: String, val importance: Int, val userSet: Boolean)

/** What to do with the pairing channel: [Create] creates a new [id] (high priority); [Use] uses the existing [id], [health] is its current state. */
sealed interface ChannelPlan {
    val id: String
    val health: PairingChannelHealth

    data class Create(override val id: String) : ChannelPlan {
        override val health: PairingChannelHealth get() = PairingChannelHealth.Ready
    }

    data class Use(override val id: String, override val health: PairingChannelHealth) : ChannelPlan
}

/**
 * The choice of pairing channel (a pure function, easy to test). A channel's importance cannot be changed by the app once created:
 * if an old version created it not high enough and the user has not touched it, create it again under a new id; if the user lowered or turned it off themselves it is not changed back, and the guide page points it out.
 */
object PairingChannel {
    /** Channel ids used so far, later ones newer; a fresh install uses the last one directly. */
    val IDS = listOf("pairing_code", "pairing_alert")
    /** Channels of earlier versions, deleted when seen so that settings do not show an extra item. */
    const val LEGACY = "pairing"

    fun plan(existing: List<ChannelSnapshot>): ChannelPlan {
        val current = existing.filter { it.id in IDS }.maxByOrNull { IDS.indexOf(it.id) }
            ?: return ChannelPlan.Create(IDS.last())
        val newer = IDS.getOrNull(IDS.indexOf(current.id) + 1)
        return when {
            current.importance == NotificationManager.IMPORTANCE_NONE -> ChannelPlan.Use(current.id, PairingChannelHealth.Off)
            current.importance >= NotificationManager.IMPORTANCE_HIGH -> ChannelPlan.Use(current.id, PairingChannelHealth.Ready)
            current.userSet -> ChannelPlan.Use(current.id, PairingChannelHealth.Lowered)
            newer != null -> ChannelPlan.Create(newer)
            else -> ChannelPlan.Use(current.id, PairingChannelHealth.Lowered)
        }
    }
}

/**
 * The pairing notification: high priority, with sound and vibration (follows the system in Do Not Disturb), popping up above the pairing window in system settings;
 * the input field uses RemoteInput, so the user need not leave the pairing window. The entered code goes to [PairingCodeInput].
 */
object PairingNotifier {
    const val KEY_CODE = "pairing_code"
    const val EXTRA_PORT = "pairing_port"
    private const val ID = 4401
    private const val DONE_TIMEOUT_MS = 8_000L
    /** The code-entry notification stays at most this long (same as the time for finding the pairing window), so it does not hang there forever if the app is killed. */
    private const val INPUT_TIMEOUT_MS = 10 * 60_000L
    private const val TAG = "AiraPairing"
    /**
     * The quietly prepared code-entry notification is put in a group on its own with only the group summary making sound: with no summary in the group it neither rings nor pops up (the silencing method on minSdk 30,
     * the same as what AndroidX setSilent does on older systems). No separate low-priority channel is created: some systems fold low-priority notifications into "silent notifications", where they are hard to find.
     */
    private const val QUIET_GROUP = "pairing_quiet"

    /** Makes sure there is a pairing channel and returns the one to use (the guide page prompts from it and opens its settings page). */
    fun ensureChannel(context: Context): ChannelPlan {
        val nm = context.getSystemService(NotificationManager::class.java)
        val existing = PairingChannel.IDS.mapNotNull { id ->
            nm.getNotificationChannel(id)?.let { ChannelSnapshot(id, it.importance, it.hasUserSetImportance()) }
        }
        val plan = PairingChannel.plan(existing)
        if (plan is ChannelPlan.Create) {
            nm.createNotificationChannel(
                NotificationChannel(plan.id, PhoneSetupCopy.CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                    setShowBadge(false)
                },
            )
        }
        (PairingChannel.IDS + PairingChannel.LEGACY).filter { it != plan.id }.forEach { id ->
            if (nm.getNotificationChannel(id) != null) nm.deleteNotificationChannel(id)
        }
        return plan
    }

    fun show(context: Context, notice: PairingNotice) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val channel = ensureChannel(context).id
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open)
        when (notice) {
            is PairingNotice.EnterCode -> {
                val input = RemoteInput.Builder(KEY_CODE).setLabel(PhoneSetupCopy.NOTIFY_INPUT_LABEL).setAllowFreeFormInput(true).build()
                // RemoteInput fills the result into the Intent, so it must be mutable
                val reply = PendingIntent.getBroadcast(
                    context, 1,
                    Intent(context, PairingCodeReceiver::class.java).apply { notice.port?.let { putExtra(EXTRA_PORT, it) } },
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val action = Notification.Action.Builder(null, PhoneSetupCopy.NOTIFY_ACTION, reply)
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                // Can be filled in directly on a locked screen, without asking to unlock first
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) action.setAuthenticationRequired(false)
                val text = notice.error ?: PhoneSetupCopy.NOTIFY_ENTER_TEXT
                b.setContentTitle(PhoneSetupCopy.NOTIFY_ENTER_TITLE)
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setOngoing(true)
                    // Ring and pop up on every send, including the reminder when nobody entered and the prompt after a wrong entry
                    .setOnlyAlertOnce(false)
                    .setTimeoutAfter(INPUT_TIMEOUT_MS)
                    .addAction(action.build())
                if (notice.port != null) b.setSubText(PhoneSetupCopy.NOTIFY_WINDOW_FOUND)
            }
            PairingNotice.Working -> b.setContentTitle(PhoneSetupCopy.NOTIFY_WORKING).setOngoing(true).setOnlyAlertOnce(true)
                .setProgress(0, 0, true)
            PairingNotice.Done -> b.setContentTitle(PhoneSetupCopy.NOTIFY_DONE_TITLE).setContentText(PhoneSetupCopy.NOTIFY_DONE_TEXT)
                .setAutoCancel(true).setOnlyAlertOnce(true).setTimeoutAfter(DONE_TIMEOUT_MS)
            is PairingNotice.Problem -> b.setContentTitle(notice.title).setContentText(PhoneSetupCopy.NOTIFY_PROBLEM_TEXT).setAutoCancel(true)
        }
        // The quietly prepared one: put into the notification shade without sound or pop-up (also on a high-priority channel, minSdk 30 has no setSilent)
        if (notice is PairingNotice.EnterCode && notice.quiet) b.setOnlyAlertOnce(true).setGroup(QUIET_GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        // If notifications are not allowed the system drops it; the guide page asks the user to allow them first at the pairing step
        runCatching { nm.notify(ID, b.build()) }.onFailure { Log.w(TAG, "pairing notification not posted", it) }
        // Sent out but it may still not pop up: log the master switch and the channel importance (the vendor's separate "floating notification" switch cannot be read)
        if (!nm.areNotificationsEnabled()) Log.w(TAG, "notifications are off for Aira; the pairing notice is dropped")
        else nm.getNotificationChannel(channel)?.let { if (it.importance < NotificationManager.IMPORTANCE_HIGH) Log.i(TAG, "pairing channel importance ${it.importance}; it won't pop up") }
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(ID)
    }
}
