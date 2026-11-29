package com.ganguydhrubo.aira.core.model

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Declarations for Volcano Engine Ark Seedance video generation. Based on the official Ark documentation (checked 2026-11):
 * - The data-plane Base URL is only `https://ark.cn-beijing.volces.com/api/v3` ("Base URL and authentication"); Coding Plan uses another address and cannot generate video.
 * - The values of each model (resolution / ratio / duration of "Create a video generation task"):
 *   Seedance 2.5: 4-30 seconds, 480p/720p/1080p/4k; Seedance 2.5 flash: 4-30 seconds, 480p/720p;
 *   Seedance 2.0: 4-15 seconds, 480p/720p/1080p/4k; Seedance 2.0 fast / mini: 4-15 seconds, 480p/720p.
 *   The aspect ratio can be any of 16:9, 4:3, 1:1, 3:4, 9:16, 21:9; Seedance 2.5 first-frame video supports only adaptive (follows the ratio of the first-frame image).
 *   generate_audio is supported by all 2.x (default true).
 * The full model IDs of flash / fast / mini are not given in the documentation, so they are recognised by the words in the name; models that cannot be recognised (inference endpoints ep-..., old versions) get the part all models support.
 */
object ArkSeedance : VideoBackend {
    override val id = "ark-seedance"
    override val modelHint = "doubao-seedance-2-0-260128"

    private const val HOST = "ark.cn-beijing.volces.com"
    private const val PATH = "/api/v3"

    private val ASPECTS = setOf("16:9", "9:16", "1:1", "4:3", "3:4", "21:9")
    private val BASIC_RESOLUTIONS = setOf("480p", "720p")
    private val ALL_RESOLUTIONS = setOf("480p", "720p", "1080p", "4k")

    /** A model that cannot be recognised: the values both 2.0 and 2.5 accept; with a first frame, adaptive is sent (both generations accept it), and generate_audio is not sent (the provider default is used). */
    internal val COMMON = VideoCapabilities(
        durations = 4..15, aspects = ASPECTS, resolutions = BASIC_RESOLUTIONS,
        supportsFirstFrame = true, firstFrameKeepsAspect = true, supportsAudio = false,
    )

    override fun serves(baseUrl: String): Boolean {
        val url = baseUrl.trim().toHttpUrlOrNull() ?: return false
        return url.isHttps && url.host == HOST && url.port == 443 && url.encodedPath.trimEnd('/') == PATH
    }

    override fun capabilities(model: String): VideoCapabilities {
        val id = model.trim().lowercase()
        val light = listOf("flash", "fast", "mini").any { it in id }
        return when {
            "seedance-2-5" in id -> VideoCapabilities(
                durations = 4..30, aspects = ASPECTS, resolutions = if (light) BASIC_RESOLUTIONS else ALL_RESOLUTIONS,
                supportsFirstFrame = true, firstFrameKeepsAspect = true, supportsAudio = true,
            )
            "seedance-2-0" in id -> VideoCapabilities(
                durations = 4..15, aspects = ASPECTS, resolutions = if (light) BASIC_RESOLUTIONS else ALL_RESOLUTIONS,
                supportsFirstFrame = true, firstFrameKeepsAspect = false, supportsAudio = true,
            )
            else -> COMMON
        }
    }

    override fun create(endpoint: VideoEndpoint): VideoModel = ArkSeedanceModel(
        endpoint.baseUrl, endpoint.apiKey, endpoint.model, capabilities(endpoint.model), endpoint.http, endpoint.headers,
    )
}
