package com.ganguydhrubo.aira.voicecall

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/**
 * The microphone-type foreground service of the voice call: it holds up the process during the call so the microphone is not cut when going to the background; the ongoing notification (CATEGORY_CALL)
 * carries a hang-up action. The call page is not opened when the screen is locked - tapping the notification only brings the app to the foreground.
 *
 * Single-session mutual exclusion: only one [VoiceCallSession] is hosted at a time. [attach] **refuses** a second call while there is an active session (not Ended)
 * (returns false, and the caller must destroy the new session itself) - the "refuse" semantics guarantee that only one session holds the call audio at any moment
 * (the multi-session mutual exclusion of VoiceCallAudio.requestCallAudio/abandonCallAudio relies on this layer as the backstop).
 *
 * Assembly (call page, Task 7): build the session -> `attach(context, session)`, and only a true return means the slot is taken; on false the new session is destroyed at once.
 * A microphone-type foreground service on Android 14+ can only be started with the app in the foreground, and RECORD_AUDIO is already granted at startForeground -
 * the call page builds the session only after the permission request passes, so the order is satisfied naturally.
 */
class VoiceCallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val hangupRequests = Channel<Unit>(Channel.CONFLATED)
    private var raceJob: Job? = null
    private var session: VoiceCallSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HANGUP) {
            hangupRequests.trySend(Unit)
            if (session == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val call = synchronized(companionLock) {
            val pending = pendingSession
            pendingSession = null
            pending
        }
        if (call == null || session != null) {
            // Repeated start / no session waiting to be hosted: nothing to do; if a session is already running keep it as it is
            if (session == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val promoted = runCatching {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
        }.isSuccess
        if (!promoted) {
            // If it cannot go to the foreground it is not eligible to be kept alive: give the session back to the caller's lifecycle (in the foreground the call goes on as usual, and in the background the system mute path backstops it out as MicSilent)
            synchronized(companionLock) { if (activeSession === call) activeSession = null }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        session = call
        // Clear the hang-up tap left over from the previous call, so an old signal does not hang up the new session
        while (hangupRequests.tryReceive().isSuccess) Unit
        raceSessionEnd(call)
        return START_NOT_STICKY
    }

    /** select race: the call coroutine reaches a final state by itself, or the notification hangs up, and whichever comes first wins. */
    private fun raceSessionEnd(call: VoiceCallSession) {
        raceJob = scope.launch {
            val endedNaturally = async { call.state.first { it is VoiceCallState.Ended } }
            val notified = async { hangupRequests.receive() }
            val fromNotification = select {
                endedNaturally.onAwait { false }
                notified.onAwait { true }
            }
            endedNaturally.cancel()
            notified.cancel()
            if (fromNotification) call.end(EndReason.Notification)
            detach(call)
        }
    }

    private fun detach(call: VoiceCallSession) {
        synchronized(companionLock) { if (activeSession === call) activeSession = null }
        // The old session's wrap-up is later than the new session taking over: the foreground state and notification already belong to the new session, so the old session only returns its slot and does not touch the service
        if (session !== call) return
        session = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        raceJob?.cancel()
        val call = session
        session = null
        synchronized(companionLock) { if (activeSession === call) activeSession = null }
        // The service was reclaimed by the system while the call is still alive: land a final state and release the audio, and leave no orphan call that nobody manages
        if (call != null && call.state.value !is VoiceCallState.Ended) call.end(EndReason.Hangup)
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = checkNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.voicecall_notification_channel), NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        // The call page is not opened on a locked screen: tapping only brings the app to the foreground, and the call page's show/hide is decided by the app's own state
        val open = PendingIntent.getActivity(
            this, NOTIFICATION_ID, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val hangup = PendingIntent.getService(
            this, NOTIFICATION_ID, Intent(this, VoiceCallService::class.java).setAction(ACTION_HANGUP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.voicecall_notification_ongoing))
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                addAction(Notification.Action.Builder(null, getString(R.string.voicecall_hangup), hangup).build())
            }
            .build()
    }

    companion object {
        const val CHANNEL = "aira_voice_call"
        private const val ACTION_START = "com.ganguydhrubo.aira.voicecall.START"
        private const val ACTION_HANGUP = "com.ganguydhrubo.aira.voicecall.HANGUP"
        private const val NOTIFICATION_ID = 90_119

        private val companionLock = Any()

        /** The active session that holds the slot (possibly not yet taken by the service). */
        @Volatile private var activeSession: VoiceCallSession? = null

        /** The session waiting for the service's onStartCommand to take it; the handover box between attach and service start. */
        @Volatile private var pendingSession: VoiceCallSession? = null

        /**
         * Takes the session slot and starts the foreground service. When there is an active session (not Ended) a second call is refused and false is returned,
         * and the caller must destroy the session it just built at once (end(EndReason.Hangup) or let it wrap up).
         * When startForegroundService throws (such as a background start being refused) the slot is rolled back and the exception is rethrown as it is.
         */
        fun attach(context: Context, session: VoiceCallSession): Boolean {
            synchronized(companionLock) {
                val current = activeSession
                if (current != null && current.state.value !is VoiceCallState.Ended) return false
                activeSession = session
                pendingSession = session
            }
            try {
                context.startForegroundService(Intent(context, VoiceCallService::class.java).setAction(ACTION_START))
            } catch (error: RuntimeException) {
                synchronized(companionLock) {
                    if (activeSession === session) activeSession = null
                    if (pendingSession === session) pendingSession = null
                }
                throw error
            }
            return true
        }
    }
}
