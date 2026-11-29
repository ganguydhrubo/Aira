package com.ganguydhrubo.aira.core.tool

/**
 * A tool waits inside its own execute for the user to answer a sentence (the same consent as for its own operation).
 * When nobody can be asked (unattended, timeout, the channel cannot answer) it returns null; the caller must treat that as a refusal and never consent automatically.
 */
internal interface AskPort {
    suspend fun awaitAnswer(prompt: String, options: List<String>?): String?
}
