package com.ganguydhrubo.aira.core.model

/** A video generation model: submits an asynchronous task, polls until the result, and returns a downloadable video. */
interface VideoModel {
    val name: String
    val capabilities: VideoCapabilities

    /**
     * Submits and waits until it can be downloaded; [onProgress] is called at each step of the task (the app side shows a short sentence in the user's language on the task card).
     * On failure throws [ModelError] (provider HTTP) or [VideoModelError]. When cancelled while waiting, it tries to cancel the provider task that has not started yet as well.
     */
    suspend fun generate(request: VideoRequest, onProgress: suspend (VideoJobStage) -> Unit = {}): VideoOutput
}

/** How far the asynchronous video task has got. */
enum class VideoJobStage { Submitted, Queued, Running }

/**
 * What a video model can do. Declared model by model by each provider's [VideoBackend.capabilities] per the provider's documentation; the tool and the settings page look only at this and do not know providers.
 * [firstFrameKeepsAspect]: with a first frame the output follows the aspect ratio of the first-frame image, and the aspect ratio in the request has no effect (the adapter does not send it).
 * [supportsAudio]: can generate sound synchronised with the picture (the adapter asks for sound accordingly); false for uncertain models, leaving it to the provider default.
 */
data class VideoCapabilities(
    val durations: IntRange = 4..15,
    val aspects: Set<String> = setOf("16:9", "9:16", "1:1"),
    val resolutions: Set<String> = setOf("480p", "720p"),
    val supportsFirstFrame: Boolean = true,
    val firstFrameKeepsAspect: Boolean = false,
    val supportsAudio: Boolean = false,
)

/** One generation request; reference images are read from the workspace into bytes by the app side, and the core only sends them. */
data class VideoRequest(
    val prompt: String,
    val durationSec: Int,
    val aspect: String,
    val resolution: String,
    val firstFrame: ByteArray? = null,
    val firstFrameMime: String? = null,
)

/** The generation result: either inline bytes or a download address that expires (the caller must download immediately). */
class VideoOutput(
    val bytes: ByteArray? = null,
    val url: String? = null,
    val mime: String = "video/mp4",
    val jobId: String? = null,
    val durationMs: Long? = null,
)

/**
 * The video model's own errors; HTTP / provider errors still use [ModelError].
 * [Failed] is the provider explicitly reporting that the task failed or was cancelled (no output); [Timeout] is waiting too long locally or the provider reporting the task expired;
 * [Unconfirmed] is the connection dropping after the submit request was sent, with no way to know whether the provider created the task (it may still be billing): the caller must not treat it as not submitted and retry.
 */
sealed class VideoModelError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unsupported(message: String) : VideoModelError(message)
    class BadResponse(message: String) : VideoModelError(message)
    class Timeout(message: String) : VideoModelError(message)
    class Failed(message: String) : VideoModelError(message)
    class Unconfirmed(cause: Throwable) : VideoModelError("could not confirm whether the video job was created", cause)
}
