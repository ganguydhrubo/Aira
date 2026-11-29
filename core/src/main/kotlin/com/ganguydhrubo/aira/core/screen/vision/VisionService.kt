package com.ganguydhrubo.aira.core.screen.vision

import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role

/**
 * Have the vision model look at a picture and answer a question. Built only when settings have a model that can see images;
 * the caller is responsible for not passing in pictures of protected pages or payment pages.
 *
 * It now supports a general multi-level waterfall chain of fallbacks (Waterfall Chain):
 * when the primary vision model hits 429, 503, a timeout or quota exhaustion, it automatically and smoothly switches to a fallback vision model, so the task is not interrupted and not left blind.
 */
class VisionService(
    private val model: ChatModel,
    val ops: ImageOps,
    private val fallbacks: List<ChatModel> = emptyList(),
    private val onModelSwitch: ((from: ChatModel, to: ChatModel, error: ModelError) -> Unit)? = null,
) {
    /** Build the complete vision waterfall chain list */
    constructor(
        models: List<ChatModel>,
        ops: ImageOps,
        onModelSwitch: ((from: ChatModel, to: ChatModel, error: ModelError) -> Unit)? = null,
    ) : this(models.first(), ops, models.drop(1), onModelSwitch)

    /** The vision model chain: the primary model + all fallback models */
    val chain: List<ChatModel> = listOf(model) + fallbacks

    /** When the model that actually answered is not told apart, location can be promised trustworthy only when the whole chain has been verified. */
    val groundingVerified: Boolean get() = chain.all { it.capabilities.groundingVerified }

    data class Answer(val text: String, val groundingVerified: Boolean)

    /**
     * One call without tools.
     * When the primary vision model throws [ModelError], if there is a fallback model on the chain, switch automatically and continue.
     */
    suspend fun ask(system: String, text: String, images: List<ByteArray>): String =
        askWithGrounding(system, text, images).text

    /** Trust is returned with this answer, and concurrent or later second looks must not change the properties of the model that owns the coordinates. */
    suspend fun askWithGrounding(system: String, text: String, images: List<ByteArray>): Answer {
        val parts = listOf(Part.Text(text)) + images.map { ModelImage.part(it, ops) }
        val messages = listOf(Message(Role.User, parts, Author.Aira))
        var lastError: ModelError? = null

        for (i in chain.indices) {
            val candidate = chain[i]
            try {
                val reply = candidate.complete(system, messages, emptyList())
                val answer = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                if (answer.isBlank()) throw ModelError.BadResponse("The vision model gave no answer")
                return Answer(answer, candidate.capabilities.groundingVerified)
            } catch (e: ModelError) {
                lastError = e
                val next = chain.getOrNull(i + 1)
                if (next != null) {
                    onModelSwitch?.invoke(candidate, next, e)
                    continue
                }
            }
        }
        throw lastError ?: ModelError.BadResponse("The vision model gave no answer")
    }
}
