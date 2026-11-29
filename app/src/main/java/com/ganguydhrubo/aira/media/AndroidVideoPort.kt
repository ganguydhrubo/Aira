package com.ganguydhrubo.aira.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.webkit.MimeTypeMap
import com.ganguydhrubo.aira.cap.sandbox.SandboxDirs
import com.ganguydhrubo.aira.core.cap.video.SavedVideo
import com.ganguydhrubo.aira.core.cap.video.VideoError
import com.ganguydhrubo.aira.core.cap.video.VideoFrame
import com.ganguydhrubo.aira.core.cap.video.VideoInfo
import com.ganguydhrubo.aira.core.cap.video.VideoPort
import com.ganguydhrubo.aira.core.workspace.SandboxPaths
import com.ganguydhrubo.aira.core.workspace.GatedFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The phone implementation of the video capability: reading a workspace video's metadata/extracting frames uses MediaMetadataRetriever ([VideoProbe]), and saving to the video library goes through [VideoExporter].
 * To avoid "check first, then use by path" being swapped inside the sandbox, decoding reads directly the handle verified by the workspace gate; it is not copied to the cache and not read into memory as a whole.
 */
class AndroidVideoPort(
    private val context: Context,
    private val conversationId: String,
) : VideoPort {
    private val dirs by lazy { SandboxDirs(context) }
    private val workspace: File by lazy { dirs.workspace(com.ganguydhrubo.aira.chat.WorkspaceResolver.resolveFor(context, conversationId)) }

    override suspend fun info(path: String): VideoInfo = probe(path) { g, r ->
        val m = VideoProbe.meta(r)
        VideoInfo(path, m.durationMs, m.width, m.height, mimeOf(path.substringAfterLast('.', "")), g.size, m.hasAudio)
    }

    override suspend fun frames(path: String, count: Int): List<VideoFrame> {
        val job = currentCoroutineContext()[Job]
        return probe(path) { _, r ->
            val duration = VideoProbe.meta(r).durationMs ?: 0L
            VideoProbe.sampleTimes(duration, count).mapNotNull { atMs ->
                job?.ensureActive()
                VideoProbe.frameJpeg(r, atMs, FRAME_SIDE)?.let { VideoFrame(atMs, it) }
            }
        }
    }

    /** The cover of a chat card: a frame near the start, with the long side within [maxSide]; null if it cannot be read. */
    suspend fun poster(path: String, maxSide: Int): Bitmap? =
        runCatching { probe(path) { _, r -> VideoProbe.frameBitmap(r, 0, maxSide) } }
            .getOrElse { if (it is CancellationException) throw it else null }

    override suspend fun saveToMovies(path: String, name: String?): SavedVideo {
        val rel = relative(path) ?: throw VideoError.Unsupported("the path must be under ${SandboxPaths.WORKSPACE}")
        return dirs.tree.shared {
            withContext(Dispatchers.IO) {
                dirs.gate.openRead(workspace, rel).use { g ->
                    if (g.size > MAX_BYTES) throw VideoError.TooLarge(g.size)
                    val mime = mimeOf(path.substringAfterLast('.', ""))
                    VideoExporter(context).save(g.input(), mime, name ?: path.substringAfterLast('/'))
                }
            }
        }
    }

    /** Open [path] through the workspace gate and decode on the same handle. */
    private suspend fun <T> probe(path: String, block: (GatedFile, MediaMetadataRetriever) -> T): T {
        val rel = relative(path) ?: throw VideoError.Unsupported("the path must be under ${SandboxPaths.WORKSPACE}")
        return dirs.tree.shared {
            withContext(Dispatchers.IO) {
                dirs.gate.openRead(workspace, rel).use { g ->
                    try {
                        VideoProbe.open(g) { r -> block(g, r) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: VideoError) {
                        throw e
                    } catch (e: Exception) {
                        throw VideoError.BadVideo(e.message ?: "cannot decode this video")
                    }
                }
            }
        }
    }

    private fun relative(path: String): String? {
        val prefix = SandboxPaths.WORKSPACE + "/"
        val p = path.trim()
        if (!p.startsWith(prefix)) return null
        val rel = p.removePrefix(prefix)
        if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return rel
    }

    private fun mimeOf(ext: String): String = when (ext.lowercase()) {
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "3gp" -> "video/3gpp"
        "m4v" -> "video/x-m4v"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())?.takeIf { it.startsWith("video/") } ?: "video/mp4"
    }

    companion object {
        /** The upper limit for saving or sharing one workspace video. */
        const val MAX_BYTES = 1024L * 1024 * 1024
        /** The long side of the frames shown to the model. */
        private const val FRAME_SIDE = 1280
    }
}
