package com.ganguydhrubo.aira.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * The video provider, model and protocol the user chose; the key is still saved per provider by [ProviderStore].
 * [backendId] is [com.ganguydhrubo.aira.core.model.VideoBackend.id]: when the provider's address was later changed and it no longer speaks this protocol,
 * [VideoProviders.resolve] recognises it, so the request is not sent to the wrong place.
 */
data class VideoChoice(val providerId: String, val model: String, val backendId: String)

/**
 * Video generation settings. Off by default; video_generate is offered only after it is turned on and a provider and model that can generate video are chosen.
 * [maxPerTask] is the most videos generated per task (default 1), to stop a model looping and burning money.
 * Duration, aspect ratio and clarity are user preferences; when the model does not support one, the tool falls back to a value the model supports (for capabilities see [VideoProviders.resolve]).
 */
data class VideoSettingsState(
    val enabled: Boolean = false,
    val choice: VideoChoice? = null,
    val maxPerTask: Int = 1,
    val durationSec: Int = 5,
    val aspect: String = "16:9",
    val resolution: String = "720p",
) {
    companion object {
        const val DEFAULT_MAX_PER_TASK = 1
        const val MAX_PER_TASK_LIMIT = 4
    }
}

class VideoSettings(private val prefs: SharedPreferences) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<VideoSettingsState> = _state.asStateFlow()

    fun setEnabled(on: Boolean) = update { copy(enabled = on) }
    fun setChoice(choice: VideoChoice?) = update { copy(choice = choice) }
    fun setMaxPerTask(n: Int) = update { copy(maxPerTask = n.coerceIn(1, VideoSettingsState.MAX_PER_TASK_LIMIT)) }
    fun setDurationSec(n: Int) = update { copy(durationSec = n.coerceIn(1, 60)) }
    fun setAspect(a: String) = update { copy(aspect = a) }
    fun setResolution(r: String) = update { copy(resolution = r) }

    private fun update(block: VideoSettingsState.() -> VideoSettingsState) {
        val next = _state.value.block()
        prefs.edit().putString(KEY, encode(next).toString()).apply()
        _state.value = next
    }

    private fun read(): VideoSettingsState {
        val raw = prefs.getString(KEY, null) ?: return VideoSettingsState()
        return runCatching { decode(Json.parseToJsonElement(raw).jsonObject) }.getOrNull() ?: VideoSettingsState()
    }

    private fun encode(state: VideoSettingsState): JsonObject = buildJsonObject {
        put("enabled", state.enabled)
        put("maxPerTask", state.maxPerTask)
        put("durationSec", state.durationSec)
        put("aspect", state.aspect)
        put("resolution", state.resolution)
        state.choice?.let { c ->
            put("providerId", c.providerId)
            put("model", c.model)
            put("protocol", c.backendId)
        }
    }

    private fun decode(obj: JsonObject): VideoSettingsState {
        fun bool(key: String, fallback: Boolean) = (obj[key] as? JsonPrimitive)?.booleanOrNull ?: fallback
        val providerId = (obj["providerId"] as? JsonPrimitive)?.contentOrNull
        val model = (obj["model"] as? JsonPrimitive)?.contentOrNull
        // Whether this protocol is recognised and whether the provider still matches is left to [VideoProviders.resolve]; here it is read back as is
        val backendId = (obj["protocol"] as? JsonPrimitive)?.contentOrNull
        val choice = if (providerId.isNullOrBlank() || backendId.isNullOrBlank()) null
        else VideoChoice(providerId, model.orEmpty(), backendId)
        return VideoSettingsState(
            enabled = bool("enabled", false),
            choice = choice,
            maxPerTask = ((obj["maxPerTask"] as? JsonPrimitive)?.intOrNull ?: VideoSettingsState.DEFAULT_MAX_PER_TASK)
                .coerceIn(1, VideoSettingsState.MAX_PER_TASK_LIMIT),
            durationSec = ((obj["durationSec"] as? JsonPrimitive)?.intOrNull ?: 5).coerceIn(1, 60),
            aspect = (obj["aspect"] as? JsonPrimitive)?.contentOrNull ?: "16:9",
            resolution = (obj["resolution"] as? JsonPrimitive)?.contentOrNull ?: "720p",
        )
    }

    companion object {
        private const val KEY = "video_settings"

        fun get(context: Context) = VideoSettings(
            context.applicationContext.getSharedPreferences(FeatureFlags.PREFS, Context.MODE_PRIVATE),
        )
    }
}
