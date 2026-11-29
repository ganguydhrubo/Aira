package com.ganguydhrubo.aira.core.cap.transcribe

/** Turns a workspace audio file into text. */
interface TranscribePort {
    /** The path is `/workspace/...`; reading the file, choosing the provider and sending the request are all done on the app side. */
    suspend fun transcribe(path: String, language: String?): Transcript
}

/** The transcription result; [language] is the language the provider/settings gave, null if unknown. */
class Transcript(val text: String, val language: String? = null)

/** The transcription's own error; the provider's HTTP error still uses [com.ganguydhrubo.aira.core.model.ModelError]. */
sealed class TranscribeError(message: String) : Exception(message) {
    class Unsupported(message: String) : TranscribeError(message)
    class TooLarge(val bytes: Long) : TranscribeError("audio is too large")
    class BadAudio(message: String) : TranscribeError(message)
}
