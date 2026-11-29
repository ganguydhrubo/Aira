package com.ganguydhrubo.aira.core.cap.video

import com.ganguydhrubo.aira.core.model.VideoCapabilities
import com.ganguydhrubo.aira.core.model.VideoJobStage

/** A generated video: workspace path, size/duration, cover (JPEG, may be empty). */
class VideoTake(
    val path: String,
    val durationMs: Long?,
    val width: Int,
    val height: Int,
    val poster: ByteArray? = null,
)

/** One generation request; firstFramePath is a workspace path, read into bytes by the app side and handed to the model. */
class VideoGenerationRequest(
    val prompt: String,
    val durationSec: Int,
    val aspect: String,
    val resolution: String,
    val firstFramePath: String? = null,
)

/**
 * The app-side implementation of the generation capability: calls VideoModel, downloads into the workspace, extracts a frame as the cover; progress is reported by the port itself to the task card.
 * The port does not recognise providers: which provider and what protocol is decided by [com.ganguydhrubo.aira.core.model.VideoBackend].
 */
interface VideoGenerationPort {
    val modelName: String
    val capabilities: VideoCapabilities

    /**
     * Submit, wait until it can be downloaded, save into the workspace. On failure throws ModelError/VideoModelError/VideoError.
     * At each step of the task it also reports to [onStage]: from [VideoJobStage.Submitted] the tool knows the provider has accepted it (billing starts), and a failure after that does not refund quota.
     */
    suspend fun generate(request: VideoGenerationRequest, onStage: suspend (VideoJobStage) -> Unit = {}): VideoTake
}
