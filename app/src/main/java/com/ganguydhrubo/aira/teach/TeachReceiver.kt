package com.ganguydhrubo.aira.teach

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ganguydhrubo.aira.AiraApp

/** Pause, resume, finish and give up on the notification. */
class TeachReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? AiraApp ?: return
        if (!app.teachReady) return
        when (intent.action) {
            TeachNotifier.PAUSE -> app.teach.pause()
            TeachNotifier.RESUME -> app.teach.resume()
            TeachNotifier.END -> app.teach.end()
            TeachNotifier.DISCARD -> app.teach.discard()
        }
    }
}
