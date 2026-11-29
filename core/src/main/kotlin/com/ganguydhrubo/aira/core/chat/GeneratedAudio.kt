package com.ganguydhrubo.aira.core.chat

/**
 * An audio clip that Aira generated in one conversation turn and left in the workspace. The path is a sandbox path `/workspace/out/audio/...`;
 * [durationMs] is null when it cannot be read; [text] is the script synthesised at that time (shown only in the UI); [atMs] is the time of generation.
 * Only the path is recorded, and the audio bytes are not stored in the conversation file.
 */
data class GeneratedAudio(
    val path: String,
    val durationMs: Long? = null,
    val text: String? = null,
    val atMs: Long? = null,
)
