package com.ganguydhrubo.aira.task

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.trigger.TriggerDefinition
import com.ganguydhrubo.aira.core.trigger.TriggerSource
import com.ganguydhrubo.aira.settings.FeatureFlags
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Entry point for an external script to create a scheduled task through a broadcast (com.ganguydhrubo.aira.SCHEDULE).
 * A broadcast is fire-and-forget with no return value: the reason for a refusal is written to logcat, and nothing is ever queued silently.
 */
object ExternalSchedule {
    const val ACTION = "com.ganguydhrubo.aira.SCHEDULE"

    /** At most this many accepted per minute; more than that are refused directly, not queued. */
    private const val LIMIT_PER_MINUTE = 5
    private const val WINDOW_MS = 60_000L
    private const val PREFS = "external_schedule"
    private const val KEY_RECENT = "recent_accepted_ms"
    private const val MAX_PROMPT = 4000

    enum class Outcome { Disabled, RateLimited, MissingPrompt, PromptTooLong, InvalidTime, TimeNotFuture, Scheduled }

    @Synchronized
    fun accept(context: Context, prompt: String?, at: String?): Outcome {
        val app = context.applicationContext
        if (!FeatureFlags.get(app).externalSchedule()) {
            Log.w("AiraExternal", "external schedule rejected: disabled")
            return Outcome.Disabled
        }
        val goal = prompt?.trim().orEmpty()
        if (goal.isEmpty()) {
            Log.w("AiraExternal", "external schedule rejected: missing prompt")
            return Outcome.MissingPrompt
        }
        if (goal.length > MAX_PROMPT) {
            Log.w("AiraExternal", "external schedule rejected: prompt too long")
            return Outcome.PromptTooLong
        }
        val atMs = when {
            at == null -> System.currentTimeMillis()
            else -> {
                val parsed = runCatching { Instant.parse(at.trim()).toEpochMilli() }.getOrNull()
                if (parsed == null) {
                    Log.w("AiraExternal", "external schedule rejected: invalid time")
                    return Outcome.InvalidTime
                }
                if (parsed <= System.currentTimeMillis()) {
                    Log.w("AiraExternal", "external schedule rejected: time not future")
                    return Outcome.TimeNotFuture
                }
                parsed
            }
        }
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!allowNow(prefs)) {
            Log.w("AiraExternal", "external schedule rejected: rate limited")
            return Outcome.RateLimited
        }
        val threadId = ConversationStore.shared(app).newConversation()
        val plan = TriggerDefinition(UUID.randomUUID().toString(), threadId, goal, atMs, source = TriggerSource.External)
        TriggerRuntime.schedule(app, plan)
        Log.i("AiraExternal", "external schedule accepted: id=${plan.id} at=$atMs")
        return Outcome.Scheduled
    }

    /** Record the tasks really accepted in the last minute; once [LIMIT_PER_MINUTE] are in the window, refuse. */
    private fun allowNow(prefs: SharedPreferences): Boolean {
        val now = System.currentTimeMillis()
        val recent = prefs.getString(KEY_RECENT, "").orEmpty()
            .split(',').mapNotNull { it.toLongOrNull() }
            .filter { now - it < WINDOW_MS }
        if (recent.size >= LIMIT_PER_MINUTE) return false
        prefs.edit().putString(KEY_RECENT, (recent + now).joinToString(",")).apply()
        return true
    }
}

/** Receives the external script's broadcast: prompt is required, at is optional (ISO 8601 with time zone, default is to run immediately). */
class ExternalScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ExternalSchedule.ACTION) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ExternalSchedule.accept(context, intent.getStringExtra("prompt"), intent.getStringExtra("at"))
            } catch (e: Exception) {
                Log.e("AiraExternal", "external schedule failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}
