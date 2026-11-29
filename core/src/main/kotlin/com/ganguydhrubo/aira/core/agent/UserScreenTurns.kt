package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.screen.user.UserScreen
import com.ganguydhrubo.aira.core.screen.user.UserScreenMessage
import com.ganguydhrubo.aira.core.screen.user.UserScreenPrompt
import com.ganguydhrubo.aira.core.screen.user.UserScreenSource
import kotlinx.coroutines.CancellationException
import java.time.ZoneId

/**
 * The screen the user sent in a task: the note and screenshot are read out, and the sentence that carries the screen is converted to the form given to the model (see [UserScreenPrompt]).
 * The screen in this sentence (the opening words, an interjection) is given in full: the sentence, the screenshot (when [seesImages]), and the details; those in earlier turns keep only one line.
 * When there is no [source] (this entry point has no user screen) that line is left as it is.
 */
internal class UserScreenTurns(
    private val source: UserScreenSource?,
    private val zone: ZoneId,
    private val seesImages: Boolean,
    /** When the vision model can be asked (there is view_user_screen and a vision model, and the main model cannot see images), say so in the details. */
    private val canAskVision: Boolean,
    private val image: (ByteArray) -> Part.Image,
    /** The screen given in full in this sentence (recorded into the evidence ledger). */
    private val seen: (UserScreen) -> Unit = {},
) {
    /**
     * The converted sentence: [said] is the user's sentence (the original words given to the model), [images] go inside it, and [details] follow right after (source -> body);
     * [words] is what the user typed himself (memory quotes, intent judgement, language hints and the answer's language check look only at it).
     */
    class Rendered(val said: String, val images: List<Part>, val details: List<Pair<String, String>>, val words: String)

    private val cache = HashMap<String, UserScreen?>()

    /** Converted to the form given to the model when this sentence carries a screen; null when it does not. */
    suspend fun render(raw: String): Rendered? {
        val p = UserScreenMessage.parse(raw)
        if (!p.hasScreen) return null
        val screens = p.screens.map { it to load(it) }
        screens.forEach { (_, s) -> s?.let(seen) }
        val said = screens.mapIndexed { i, (id, s) -> UserScreenPrompt.said(id, s, if (i == screens.lastIndex) p.words else "", zone) }
            .joinToString("\n")
        val images = if (!seesImages) emptyList() else screens.mapNotNull { (id, s) ->
            if (s == null || s.blocked) null else read { source?.image(id) }?.let(image)
        }
        val details = screens.mapNotNull { (_, s) ->
            s?.let { "user's screen · ${it.app}" to UserScreenPrompt.detail(it, p.words.isEmpty(), canAskVision && !it.blocked, zone) }
        }
        return Rendered(said, images, details, p.words)
    }

    /** The user's words in earlier turns (the original words and interjections): the screen line is collapsed into a one-line note. */
    suspend fun collapse(turns: List<Turn>): List<Turn> {
        if (turns.none { t -> UserScreenMessage.has(t.userText) || t.steers.any(UserScreenMessage::has) }) return turns
        turns.flatMap { listOf(it.userText) + it.steers }.flatMap { UserScreenMessage.parse(it).screens }.distinct().forEach { load(it) }
        fun one(text: String) = UserScreenPrompt.collapse(text, { cache[it] }, zone)
        return turns.map { t -> t.copy(userText = one(t.userText), steers = t.steers.map(::one)) }
    }

    /** When the answer carries a screen (when Aira asked you and you double-tapped the capsule): converted to a passage of text, and the screenshot is viewed with the look-back tool. */
    suspend fun asText(raw: String): String {
        val r = render(raw) ?: return raw
        return (listOf(r.said) + r.details.map { it.second }).joinToString("\n\n")
    }

    private suspend fun load(id: String): UserScreen? = cache.getOrPut(id) { read { source?.screen(id) } }

    private inline fun <T> read(block: () -> T?): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
}
