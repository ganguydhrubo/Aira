package com.ganguydhrubo.aira.chat

import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.core.agent.SystemPrompt
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.screen.user.UserScreenMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.Character.UnicodeScript

/**
 * The conversation title: when the first sentence is sent, the model is asked once to make one, and it is never changed afterwards. The model gets only the text of the first sentence (no screen, history or anything else);
 * if none can be made (no model, an error, a timeout, a reply that does not look like a title) nothing is recorded, and the UI keeps using the first sentence as before.
 */
object ConversationTitler {
    const val TIMEOUT_MS = 8_000L
    private const val MAX_TITLE_CJK = 16
    private const val MAX_TITLE_ALPHABETIC = 40
    private const val MAX_INPUT = 400

    /**
     * When conversation [id] has no title yet and no turn has been saved, one is made from [first] and recorded. [models] are tried in order (the light model first, the main model as the fallback).
     * Not made when only a screen was sent with no text. Never throws (cancellation is still rethrown as usual).
     */
    suspend fun ensure(
        store: ConversationStore,
        id: String,
        first: String,
        models: () -> List<ChatModel>,
        language: String? = null,
    ) {
        if (store.title(id) != null || store.turns(id).isNotEmpty()) return
        val title = generate(models(), first, language = language) ?: return
        store.setTitle(id, title)
    }

    suspend fun generate(
        models: List<ChatModel>,
        first: String,
        timeoutMs: Long = TIMEOUT_MS,
        language: String? = null,
    ): String? {
        // A web page description does not count as the first sentence; with only selected text and no words written, the title is made from the selected text
        val page = AttachedPage.parse(first)
        val said = page.words.ifBlank { page.page?.selection.orEmpty() }
        val words = UserScreenMessage.parse(said).words.take(MAX_INPUT)
        if (words.isBlank()) return null
        val input = "<message>\n" + words.replace(TAG, "") + "\n</message>"
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        val systemPrompt = SystemPrompt.withLanguage(Prompts.role("conversation_title"), language)
        for (m in models.distinct()) {
            val title = try {
                withTimeoutOrNull(timeoutMs) {
                    val reply = m.complete(systemPrompt, messages, emptyList())
                    clean(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (title != null) return title
        }
        return null
    }

    private val TAG = Regex("</?\\s*message\\s*>", RegexOption.IGNORE_CASE)
    private val WRAP = "\"'“”‘’\u300C\u300D\u300E\u300F`*#".toSet()
    private val TAIL = "\u3002.!\uFF01?\uFF1F,;:\u3001 ".toSet()

    /** The first line with text in the reply becomes the title: quotes at both ends, trailing punctuation and a "Title:" prefix are removed, long ones are truncated, and an empty one gives null. */
    fun clean(raw: String): String? {
        var t = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        t = t.replace(Regex("^title\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        t = t.trim { it in WRAP || it.isWhitespace() }.trimEnd { it in TAIL }.trim { it in WRAP || it.isWhitespace() }
        val maxTitle = if (hasCjk(t)) MAX_TITLE_CJK else MAX_TITLE_ALPHABETIC
        return t.take(maxTitle).takeIf(String::isNotBlank)
    }

    /** Identifies the script by code point, including compatibility ideographs and ideographs outside the Basic Multilingual Plane. */
    private fun hasCjk(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val codePoint = Character.codePointAt(text, index)
            when (UnicodeScript.of(codePoint)) {
                UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL -> return true
                else -> Unit
            }
            index += Character.charCount(codePoint)
        }
        return false
    }
}
