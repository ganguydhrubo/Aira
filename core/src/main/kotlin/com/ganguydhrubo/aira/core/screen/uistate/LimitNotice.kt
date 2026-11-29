package com.ganguydhrubo.aira.core.screen.uistate

/**
 * A "limit reached" statement newly appearing on the UI after an action: today's count used up, operating too often, come back tomorrow and the like.
 * Only short text that appears after the action counts (a toast, a dialog, the words of a page dialog): what was already on the screen before the action (explanatory text, a help page) does not count,
 * and long paragraphs do not count. It is recognised by wording only, not by website or app.
 */
object LimitNotice {
    /** Whitespace is removed and case ignored when comparing. */
    val WORDS = listOf(
        "limitexceeded", "exceededthelimit", "exceededyourlimit", "quotareached", "quotaexceeded", "outofattemptsfortoday", "noattemptsleft",
        "toofrequent", "operationtoofrequent", "requeststoofrequent",
        "limitreached", "reachedthelimit", "reachedyourlimit", "reachedthedailylimit", "reachedyourdailylimit", "dailylimit",
        "tryagaintomorrow", "comebacktomorrow", "toomanyrequests", "doingthattoooften",
    )

    /** Statements like "reached the messaging limit" or "exceeded the daily application limit" with a few words in between. */
    private val REACHED = Regex("(reached|exceeded)[^,.!?]{0,24}limit")

    /** The upper limit of what counts as "short text" (number of characters with whitespace removed): one or two sentences in a toast or dialog. */
    private const val MAX_CHARS = 120

    /** [before] is the screen before the action (null if it cannot be read, in which case everything on the screen counts as new); returns the newly appeared sentence, null if none. */
    fun find(before: ScreenSnapshot?, after: ScreenSnapshot?): String? {
        after ?: return null
        val earlier = before?.let(::texts).orEmpty().map(::compact).toSet()
        return texts(after).firstOrNull { t ->
            val c = compact(t)
            c.length <= MAX_CHARS && c !in earlier && (WORDS.any { it in c } || REACHED.containsMatchIn(c))
        }?.trim()
    }

    private fun texts(s: ScreenSnapshot): List<String> =
        s.elements.filter { !it.editable && !it.hint && it.name.isNotBlank() }.map { it.name } + listOfNotNull(s.web?.dialog?.message)

    private fun compact(t: String) = t.filterNot(Char::isWhitespace).lowercase()
}
