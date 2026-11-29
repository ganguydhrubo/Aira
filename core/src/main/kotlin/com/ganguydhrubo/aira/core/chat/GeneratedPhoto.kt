package com.ganguydhrubo.aira.core.chat

/**
 * An image that Aira generated in one conversation turn and left in the workspace. The path is a sandbox path `/workspace/out/images/...`;
 * [width]/[height] are 0 when they cannot be read; [prompt] is the prompt given to the model at that time (shown only in the UI); [atMs] is the time of generation.
 * Only the path is recorded, and the image bytes are not stored in the conversation file.
 */
data class GeneratedPhoto(
    val path: String,
    val width: Int = 0,
    val height: Int = 0,
    val prompt: String? = null,
    val atMs: Long? = null,
)
