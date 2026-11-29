package com.ganguydhrubo.aira.core.model

import okhttp3.OkHttpClient

/**
 * The connection information needed to build a video model: address, key, model name and request headers all come from the provider the user chose.
 * The key is only put here and handed to the adapter; it does not go into logs or error text.
 */
class VideoEndpoint(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val http: OkHttpClient,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * The declaration of one video generation interface (protocol): which provider addresses speak this protocol, what each model can do, and how to build the adapter.
 *
 * Video generation is a capability of a provider, and not every provider has it: the settings page lists only providers that [serves] recognises, and a task builds a port only for recognised ones.
 * To connect a new one: write a [VideoModel] adapter, add a [VideoBackend], and register it in [VideoBackends.all];
 * the tool (`video_generate`), the app-side generation port and the tasks need no change. The provider must be mainstream and trustworthy (see the project rules).
 */
interface VideoBackend {
    /** The name stored in settings; entries can only be appended, never renamed or removed. */
    val id: String

    /** The example for the model input box on the settings page (the model ID in the official documentation). */
    val modelHint: String

    /** Whether this provider's Base URL speaks this protocol. Only addresses stated in the official documentation are recognised; custom addresses and relays are never recognised. */
    fun serves(baseUrl: String): Boolean

    /** What [model] can do, declared model by model per the official documentation; a model that cannot be recognised (such as an inference endpoint ID) gets the part all models support. */
    fun capabilities(model: String): VideoCapabilities

    fun create(endpoint: VideoEndpoint): VideoModel
}

/** The video generation protocols already connected. */
object VideoBackends {
    val all: List<VideoBackend> = listOf(ArkSeedance)

    fun of(id: String?): VideoBackend? = all.firstOrNull { it.id == id }

    /** Which protocol this provider address can use to generate video; null when none is recognised. */
    fun forBaseUrl(baseUrl: String): VideoBackend? = all.firstOrNull { it.serves(baseUrl) }
}
