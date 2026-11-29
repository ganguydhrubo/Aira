package com.ganguydhrubo.aira.core.screen.user

import com.ganguydhrubo.aira.core.screen.observation.Untrusted
import com.ganguydhrubo.aira.core.prompt.Feedback
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * How a message carrying the user's screen is written for the model, only here. Kept apart from images in the gallery (attachments, still files):
 * - the user's message itself is written as "the user just captured the screen he is looking at (app, time), no note / note: ..." (when screenshots are not allowed it says honestly nothing was captured);
 * - the text and number on the screen are another section of context ([detail]), and when there is no note the rule of guessing the intent from the screen is added;
 * - screens from earlier turns shrink to one line ([earlier]): the app, the time and the first few words on the screen, and to look again, look back by number.
 */
object UserScreenPrompt {
    /** How many characters of the beginning of that screen are kept from earlier turns. */
    const val GIST_CHARS = 40

    private val TIME = DateTimeFormatter.ofPattern("MMM d HH:mm", Locale.ENGLISH)

    fun time(at: Long, zone: ZoneId): String = TIME.format(Instant.ofEpochMilli(at).atZone(zone))

    /** The user's message: [screen] null means the screenshot is no longer there. */
    fun said(id: String, screen: UserScreen?, words: String, zone: ZoneId): String {
        if (screen == null) return listOf(Feedback.format("user_screen.missing", "id" to id), words).filter(String::isNotBlank).joinToString("\n")
        val vars = arrayOf("app" to screen.app, "time" to time(screen.takenAt, zone), "words" to words)
        return when {
            screen.blocked && words.isEmpty() -> Feedback.format("user_screen.blocked", *vars)
            screen.blocked -> Feedback.format("user_screen.blocked_with_words", *vars)
            words.isEmpty() -> Feedback.format("user_screen.sent", *vars)
            else -> Feedback.format("user_screen.sent_with_words", *vars)
        }
    }

    /**
     * The details of this screen (the context body): number, app, time, the text on the screen (wrapped with the untrusted marker: the text on the screen was written by others or the app);
     * with [noWords] the rule of guessing the intent from the screen is appended, and with [askVision] it says that if the picture cannot be seen the vision model can be asked. For a page that does not allow screenshots it only says it cannot be captured and what to reply.
     */
    fun detail(screen: UserScreen, noWords: Boolean, askVision: Boolean, zone: ZoneId): String {
        if (screen.blocked) return Feedback["user_screen.blocked_reply"]
        val lines = if (screen.lines.isEmpty()) Feedback["user_screen.no_text"]
            else Untrusted.wrap(screen.lines.joinToString("\n") { "(${it.x},${it.y}) ${it.text}" })
        val head = Feedback.format(
            "user_screen.detail", "id" to screen.id, "app" to screen.app,
            "package" to (screen.packageName?.takeIf { it != screen.app }?.let { "($it)" }.orEmpty()),
            "time" to time(screen.takenAt, zone), "lines" to lines,
        )
        return listOfNotNull(head, Feedback["user_screen.ask_vision"].takeIf { askVision }, Feedback["user_screen.no_words"].takeIf { noWords })
            .joinToString("\n\n")
    }

    /** A screen from an earlier turn collapsed into one line; when the screenshot is no longer there it only says it is gone. */
    fun earlier(id: String, screen: UserScreen?, zone: ZoneId): String {
        if (screen == null) return Feedback.format("user_screen.missing", "id" to id)
        val vars = arrayOf("id" to id, "app" to screen.app, "time" to time(screen.takenAt, zone))
        if (screen.blocked) return Feedback.format("user_screen.earlier_blocked", *vars)
        val gist = gist(screen) ?: return Feedback.format("user_screen.earlier_blank", *vars)
        return Feedback.format("user_screen.earlier", *vars, "gist" to gist)
    }

    /** The first few words on the screen (skipping very short fragments), for the line of earlier turns; null if no text. */
    fun gist(screen: UserScreen): String? {
        val text = screen.lines.map { it.text }.filter { it.length >= 2 }.joinToString(" ").ifEmpty { return null }
        return if (text.length <= GIST_CHARS) text else text.take(GIST_CHARS) + "…"
    }

    /** What the user said in an earlier turn: the screen line is replaced by [earlier], with the note after it (one line). */
    fun collapse(text: String, lookup: (String) -> UserScreen?, zone: ZoneId): String {
        val p = UserScreenMessage.parse(text)
        if (!p.hasScreen) return text
        return (p.screens.map { earlier(it, lookup(it), zone) } + p.words.replace('\n', ' ')).filter(String::isNotBlank).joinToString(" ")
    }
}
