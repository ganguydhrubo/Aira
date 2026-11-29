package com.ganguydhrubo.aira.core.chat

/**
 * A video that Aira generated in one conversation turn and left in the workspace. The path is a sandbox path `/workspace/out/video/...`;
 * [durationMs]/[width]/[height] are read from the finished product, and are null / 0 when they cannot be read; [prompt] is the description at that time (shown only in the UI);
 * [atMs] is the time of generation. Only the path is recorded, and the video bytes are not stored in the conversation file.
 */
data class GeneratedVideo(
    val path: String,
    val durationMs: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    val prompt: String? = null,
    val atMs: Long? = null,
)