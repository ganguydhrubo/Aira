package com.ganguydhrubo.aira.core.cap.video

/** Metadata of a video in the workspace. 0/null when it cannot be read. */
class VideoInfo(
    val path: String,
    val durationMs: Long?,
    val width: Int,
    val height: Int,
    val mime: String,
    val bytes: Long,
    val hasAudio: Boolean,
)

/** One frame taken from a video; the JPEG has already been scaled to a size the model can view. */
class VideoFrame(val atMs: Long, val jpeg: ByteArray)

/** A video saved into the movies library. */
class SavedVideo(val savedAs: String, val uri: String, val bytes: Long)

/**
 * The app-side implementation of the video capability: reads the metadata of videos in the workspace, extracts frames for the model to look at, and saves videos into the movies library.
 * Path normalisation, symbolic link checks and media decoding are all done on the app side; the core recognises only `/workspace/...`.
 */
interface VideoPort {
    suspend fun info(path: String): VideoInfo

    /** Takes [count] frames evenly (1-12); frames that cannot be taken are skipped. */
    suspend fun frames(path: String, count: Int): List<VideoFrame>

    suspend fun saveToMovies(path: String, name: String?): SavedVideo
}

/** The video's own error; cannot be read / cannot be decoded / too large. */
sealed class VideoError(message: String) : Exception(message) {
    class Unsupported(message: String) : VideoError(message)
    class TooLarge(val bytes: Long) : VideoError("video is too large")
    class BadVideo(message: String) : VideoError(message)
}
