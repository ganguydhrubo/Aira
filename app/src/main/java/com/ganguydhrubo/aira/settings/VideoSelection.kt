package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.model.VideoBackend
import com.ganguydhrubo.aira.core.model.VideoBackends
import com.ganguydhrubo.aira.core.model.VideoCapabilities

/** A provider that can generate video, and the video protocol it speaks. */
data class VideoProvider(val provider: Provider, val backend: VideoBackend)

/**
 * Whether the stored video choice matches the current providers.
 * When it does not match ([Stale]) the choice is not cleared (if the user changes the address back it can be used again), but no generation port is built in tasks, the settings page explains the reason, and a request is never sent to an address that does not speak this protocol.
 */
sealed interface VideoSelection {
    /** No provider chosen yet. */
    data object None : VideoSelection

    /** A usable provider was chosen, but no model has been filled in yet. */
    data class NoModel(val target: VideoProvider) : VideoSelection

    data class Ready(val target: VideoProvider, val model: String, val capabilities: VideoCapabilities) : VideoSelection

    data class Stale(val reason: Reason) : VideoSelection

    enum class Reason {
        /** The chosen provider was deleted. */
        ProviderRemoved,

        /** The provider is still there, but the address changed, and it no longer speaks the video protocol chosen originally (or this version does not recognise that protocol). */
        NoLongerCompatible,
    }
}

/** Filters providers by the declarations in [VideoBackends] and checks the stored choice; a pure function, touching no storage. */
object VideoProviders {
    fun compatible(providers: List<Provider>): List<VideoProvider> =
        providers.mapNotNull { p -> VideoBackends.forBaseUrl(p.baseUrl)?.let { VideoProvider(p, it) } }

    /** The names of provider templates that can generate video (chosen when adding a provider): the settings page uses them to prompt the user when there are none. */
    fun presetLabels(): List<String> =
        ProviderPresets.all.filter { VideoBackends.forBaseUrl(it.baseUrl) != null }.map { it.label }.distinct()

    fun resolve(choice: VideoChoice?, providers: List<Provider>): VideoSelection {
        choice ?: return VideoSelection.None
        val provider = providers.firstOrNull { it.id == choice.providerId }
            ?: return VideoSelection.Stale(VideoSelection.Reason.ProviderRemoved)
        val backend = VideoBackends.of(choice.backendId)?.takeIf { it.serves(provider.baseUrl) }
            ?: return VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible)
        val target = VideoProvider(provider, backend)
        val model = choice.model.trim()
        if (model.isEmpty()) return VideoSelection.NoModel(target)
        return VideoSelection.Ready(target, model, backend.capabilities(model))
    }
}
