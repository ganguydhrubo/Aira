package com.ganguydhrubo.aira.settings

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.task.TaskService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Foreground service while signing in with ChatGPT: keeps the process alive while Aira is in the background and the user signs in in the browser, so the system does not freeze it,
 * so the local callback has someone to receive it and the token exchange is not delayed. It shows only one quiet notification, with a "Cancel" action for this sign-in.
 * It does no work itself: sign-in runs in [ChatGptSignIns]; this watches its running flag and stops as soon as sign-in ends (success, failure, cancel, timeout).
 */
class ChatGptSignInService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val signIns get() = (application as AiraApp).chatGptSignIn
    private var watch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TaskService.ensureChannels(this)
        // After startForegroundService it must enter the foreground quickly, even if it is about to stop; if it cannot, stop here and sign-in goes on as normal (just without this protection)
        val foreground = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
        }.onFailure { Log.w(TAG, "sign-in service could not enter the foreground", it) }.isSuccess
        if (intent?.action == ACTION_CANCEL) signIns.cancel()
        if (FeatureFlags.get(this).quitRequested()) signIns.cancel()
        if (!foreground || FeatureFlags.get(this).quitRequested()) {
            stopSelf()
            return START_NOT_STICKY
        }
        watch?.cancel()
        watch = scope.launch {
            signIns.running.first { !it }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        // If the process is gone the sign-in is gone too, no need to rebuild
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val cancel = PendingIntent.getService(this, 1, Intent(this, ChatGptSignInService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, TaskService.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(signIns.noticeTitle ?: tr(R.string.chatgpt_signin_notif_title))
            .setContentText(signIns.noticeBody ?: tr(R.string.chatgpt_signin_notif_body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(TaskService.openApp(this))
            .addAction(Notification.Action.Builder(null, tr(R.string.cancel), cancel).build())
            .build()
    }

    companion object {
        private const val TAG = "AiraChatGpt"
        private const val ACTION_CANCEL = "com.ganguydhrubo.aira.chatgpt.CANCEL_SIGN_IN"
        /** Kept apart from the task and computer-connection notifications. */
        private const val NOTIFICATION_ID = 30_002

        /** Called when sign-in starts (the user just tapped sign in, Aira is in the foreground, so a foreground service may start); throws if it cannot start, and the caller records it. */
        fun start(context: Context) {
            if (FeatureFlags.get(context).quitRequested()) return
            context.startForegroundService(Intent(context, ChatGptSignInService::class.java))
        }
    }
}
