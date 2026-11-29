package com.ganguydhrubo.aira.core.cap.audio

import com.ganguydhrubo.aira.core.model.SavedAudio
import com.ganguydhrubo.aira.core.model.StoredAudio
import com.ganguydhrubo.aira.core.model.TtsCapabilities
import com.ganguydhrubo.aira.core.model.TtsRequest
import com.ganguydhrubo.aira.core.model.TtsResponse

/**
 * The app-side implementation of the audio capability: calls TTS, writes the synthesised result into the workspace, and saves workspace audio into the music library.
 * Path normalisation, symbolic link checks and file handle verification are all done on the app side; the core recognises only `/workspace/...`.
 */
interface AudioPort {
    val modelName: String
    val capabilities: TtsCapabilities

    /** Synthesises a piece of speech; on failure throws [com.ganguydhrubo.aira.core.model.ModelError] or [com.ganguydhrubo.aira.core.model.TtsError]. */
    suspend fun synthesize(request: TtsRequest): TtsResponse

    /** Writes the synthesised result into the workspace at `/workspace/out/audio/`, returning the final path; writing goes through the workspace gate. */
    suspend fun store(response: TtsResponse, nameHint: String?, text: String): StoredAudio

    /** Saves workspace audio into `Music/Aira` (MediaStore.Audio). */
    suspend fun saveToMusic(path: String, name: String?): SavedAudio

    /** Synthesises and plays a piece of speech on this device (not written to the workspace, not sent); on failure it throws the same errors. */
    suspend fun speak(request: TtsRequest)
}
