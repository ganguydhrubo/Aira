package com.ganguydhrubo.aira.proactive

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ganguydhrubo.aira.AiraApp

/**
 * Notification listener of the proactive feature. The component is disabled by default and enabled by [ProactiveRuntime] only when the feature is turned on (only then is Aira in the system's "Notification access" list).
 * It only forwards system callbacks to [ProactiveRuntime]; before it is connected it does nothing.
 */
class NoticeListenerService : NotificationListenerService() {
    private val runtime get() = (application as AiraApp).proactive

    override fun onListenerConnected() {
        runtime.onConnected(this)
    }

    override fun onListenerDisconnected() {
        // After disconnecting, no method of this listener may be called; afterwards only [ProactiveRuntime] can ask the system to rebind, via the static requestRebind
        runtime.onDisconnected(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        sbn?.let(runtime::onPosted)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        // The user opened, swiped away or cleared: already seen, so remove from the inbox; an app withdrawing it, timeouts and the like do not count
        if (sbn != null && reason in SEEN_REASONS) runtime.onSeen(sbn.key, reason)
    }

    /** Ask the system to unbind; only valid while connected, and calling it while not connected throws, which is swallowed here. Returns whether the request was sent. */
    fun unbindQuietly(): Boolean = runCatching { requestUnbind() }.isSuccess

    /**
     * The notifications currently in the shade; null when unreadable -- the system may give null, or throw (not yet connected, just disconnected).
     * Unreadable must be told apart from "the shade is empty": for the former this catch-up counts as not done and must be retried.
     */
    fun activeOrNull(): Array<StatusBarNotification>? = runCatching { activeNotifications }.getOrNull()

    /** The importance the system gave this notification (NotificationManager.IMPORTANCE_*); null when unreadable (not yet connected, the system gave none). */
    fun importanceOf(key: String): Int? = runCatching {
        val ranking = Ranking()
        if (currentRanking.getRanking(key, ranking)) ranking.importance else null
    }.getOrNull()

    companion object {
        val SEEN_REASONS = setOf(REASON_CLICK, REASON_CANCEL, REASON_CANCEL_ALL)
    }
}
