package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.trPlural

/** Text computed from state on the chat page; touches no UI, tested directly in unit tests. */
object ChatCopy {
    /** Greeting for an empty conversation, by time of day. */
    fun greeting(hour: Int): String = when (hour) {
        in 5..10 -> tr(R.string.chat_greeting_morning)
        in 11..12 -> tr(R.string.chat_greeting_noon)
        in 13..17 -> tr(R.string.chat_greeting_afternoon)
        in 18..22 -> tr(R.string.chat_greeting_evening)
        else -> tr(R.string.chat_greeting_night)
    }

    val EMPTY_PROMPT get() = tr(R.string.chat_empty_prompt)
    /** One value-proposition line in an empty conversation: what Aira can do. */
    val EMPTY_VALUE get() = tr(R.string.chat_empty_value)

    /** Kind of built-in example; decides which app icon the card uses. */
    enum class ExampleKind { Web, Follow, GroupChat, Share, Alarm, Schedule }
    data class Example(val kind: ExampleKind, val title: String, val prompt: String, val blurb: String? = null)

    /**
     * Promo cards at the top of an empty conversation, hard-coded here, fetched each time for the current UI language, so what a tap fills in is also in the current language.
     * GitHub star, X follow, share Aira with friends.
     * Tasks the user adds themselves are not here; they are in the plus panel of the input box.
     */
    val promos get() = listOf(
        Example(ExampleKind.Web, tr(R.string.chat_example_github_star_title), tr(R.string.chat_example_github_star), tr(R.string.chat_example_github_star_blurb)),
        Example(ExampleKind.Follow, tr(R.string.chat_example_follow_title), tr(R.string.chat_example_follow), tr(R.string.chat_example_follow_blurb)),
        Example(ExampleKind.Share, tr(R.string.chat_example_share_title), tr(R.string.chat_example_share), tr(R.string.chat_example_share_blurb)),
    )

    /**
     * Content used once to initialise the recommended tasks (the list in the plus panel). Used only when nothing has been saved on this device yet,
     * after that it is the user own list and is not added back because of a language change or an upgrade.
     */
    val examples get() = listOf(
        Example(ExampleKind.Alarm, tr(R.string.chat_example_alarms_title), tr(R.string.chat_example_alarms)),
        Example(ExampleKind.Schedule, tr(R.string.chat_example_schedule_title), tr(R.string.chat_example_schedule)),
    )

    fun recommendationSeeds(): List<Pair<String, String>> = examples.map { it.title to it.prompt }

    /**
     * Examples that were once in the recommended tasks and no longer are: PDF summary, and the three that moved into the hard-coded promo cards at the top.
     * On upgrade, the ones the user did not touch are cleared from the recommended list; edited ones stay, since they are already the user own tasks.
     * They were saved in the UI language of that time, so the original text of every language is compared.
     */
    fun retiredRecommendationSeeds(context: android.content.Context): List<Pair<String, String>> {
        val ids = listOf(
            R.string.chat_example_pdf_title to R.string.chat_example_pdf,
            R.string.chat_example_github_star_title to R.string.chat_example_github_star,
            R.string.chat_example_follow_title to R.string.chat_example_follow,
            R.string.chat_example_group_summary_title to R.string.chat_example_group_summary,
        )
        return com.ganguydhrubo.aira.i18n.AppLanguage.entries.mapNotNull { it.tag }.flatMap { tag ->
            val config = android.content.res.Configuration(context.resources.configuration)
            config.setLocale(java.util.Locale.forLanguageTag(tag))
            val res = context.createConfigurationContext(config).resources
            ids.mapNotNull { (t, p) -> runCatching { res.getString(t) to res.getString(p) }.getOrNull() }
        }.distinct()
    }

    /** Title of the chat page top bar: always the app name; the subtitle says what is happening now. */
    const val APP_TITLE = "Aira"

    /** Name of a conversation: the first message (first line only, attachment lines do not count; when only the screen was sent it is "Your screen right now"); empty for an empty conversation. The sidebar uses it to refer to the conversation. */
    fun title(exchanges: List<Exchange>): String =
        exchanges.firstOrNull { it.goal.isNotBlank() }?.goal?.let(::plainTitle).orEmpty()

    /**
     * How one user message becomes a title: remove the page description ([AttachedPage]), quote ([QuoteMessage]), attachment lines (when only an attachment was sent it is something like "Photo" or "contract.pdf") and the screen line (when only the screen was sent it is "Your screen right now"),
     * keep only the first line.
     */
    fun plainTitle(text: String): String =
        ScreenCopy.plain(AttachmentMessage.plain(QuoteMessage.words(AttachedPage.words(text)))).lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    /**
     * Title of a branch: the source title (or the first message) plus a localised suffix, total length at most [max] characters.
     * The source title is the part truncated and the suffix stays; truncated by code point, so an emoji is never cut in half.
     */
    fun branchTitle(base: String, suffix: String, max: Int = 24): String {
        val room = (max - suffix.length).coerceAtLeast(0)
        var end = 0
        var taken = 0
        while (end < base.length && taken < room) {
            end += Character.charCount(base.codePointAt(end))
            taken++
        }
        return base.substring(0, end).trimEnd() + suffix
    }

    enum class Tone { Accent, Warn, Ok }

    /** Top bar subtitle: this conversation keeps a page running in the background (when no task is running). */
    val KEPT_PAGE: String get() = tr(R.string.kept_chat_sub)

    /** Top bar subtitle: what is being done (accent colour) or waiting for you (orange); null when no task is running. [place] is the app or site being operated. */
    fun subtitle(ex: Exchange?, place: String?): Pair<String, Tone>? = when (ex?.status) {
        null -> null
        ExchangeStatus.Working -> (if (place.isNullOrBlank()) tr(R.string.chat_working) else tr(R.string.chat_working_on, place)) to Tone.Accent
        ExchangeStatus.WaitingUnlock -> tr(R.string.chat_wait_unlock) to Tone.Warn
        is ExchangeStatus.Queued -> tr(R.string.chat_queued) to Tone.Accent
        is ExchangeStatus.NeedsTakeover, is ExchangeStatus.NeedsInput,
        is ExchangeStatus.NeedsConfirmation, is ExchangeStatus.Paused -> tr(R.string.chat_waiting_for_you) to Tone.Warn
        else -> null
    }

    /** Progress line: while running it is the current progress, when stopped waiting for you it is "Paused". */
    fun progressLine(ex: Exchange): String =
        if (paused(ex.status)) tr(R.string.chat_paused) else liveLine(ex) ?: tr(R.string.chat_working)

    /** The task stopped waiting for you (needs you to handle, answer, approve, unlock, or tap continue). */
    fun paused(status: ExchangeStatus): Boolean =
        status is ExchangeStatus.NeedsTakeover || status is ExchangeStatus.NeedsInput ||
            status is ExchangeStatus.NeedsConfirmation || status is ExchangeStatus.Paused || status == ExchangeStatus.WaitingUnlock

    /** Elapsed time at the right of the progress line: "0:24", "12:05", "1:02:03". */
    fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = s % 3600 / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /** While running, steps list only the latest few; the earlier ones fold into one line "n earlier steps", tap to expand them all. */
    const val VISIBLE_STEPS = 5

    fun earlierSteps(n: Int) = trPlural(R.plurals.chat_earlier_steps, n)

    /** Small text line under the steps when operating the phone in the background. */
    val BACKGROUND_NOTE get() = tr(R.string.chat_background_note)

    /**
     * Result of one action (the effect code in the record to a sentence for people). Error codes only mean something to developers,
     * so people always get "Did not work"; except the few kinds declined by policy ([declinedLabel]). The run process page uses the same wording.
     */
    fun effectLabel(effect: String?): String = when (effect) {
        "changed", "done", "place_changed" -> tr(R.string.result_effective)
        "small_change" -> tr(R.string.effect_small_change)
        "unchanged", "no_effect" -> tr(R.string.result_unchanged)
        "completed" -> tr(R.string.result_completed)
        null, "" -> ""
        else -> declinedLabel(effect) ?: tr(R.string.step_failed)
    }

    /**
     * Writing memory, saving skills, editing profile are declined by policy (not said by the user, sensitive, no explicit request to change or delete): this is not a fault,
     * and writing "Did not work" would make people think it is broken. Explains the decline and the reason; other error codes return null.
     */
    fun declinedLabel(code: String?): String? = when (code) {
        "quote_not_from_user", "content_not_from_user" -> tr(R.string.step_declined_not_said)
        "inference_not_requested" -> tr(R.string.step_declined_not_requested)
        "sensitive" -> tr(R.string.step_declined_sensitive)
        "edit_not_requested" -> tr(R.string.step_declined_not_asked)
        else -> null
    }

    /** After expanding a step, one line per item: what was done · to what · result (omitted when the result is empty). */
    fun actionLine(a: StepAction): String =
        listOfNotNull(a.label, a.target?.takeIf(String::isNotBlank), effectLabel(a.effect).takeIf(String::isNotBlank)).joinToString(" · ")

    fun placeholder(mode: ComposerMode, hasHistory: Boolean): String = when (mode) {
        ComposerMode.Busy -> tr(R.string.chat_placeholder_busy)
        ComposerMode.Answer -> tr(R.string.chat_placeholder_answer)
        ComposerMode.Idle -> if (hasHistory) tr(R.string.chat_placeholder_more) else EMPTY_PROMPT
    }

    /** Centered grey text when press-and-hold to talk is available: tells people they can hold to talk or tap to type; while a task runs, what is said is an extra message. */
    fun voicePlaceholder(mode: ComposerMode): String = when (mode) {
        ComposerMode.Busy -> tr(R.string.voice_placeholder_busy)
        ComposerMode.Answer -> tr(R.string.voice_placeholder_answer)
        ComposerMode.Idle -> tr(R.string.voice_placeholder_idle)
    }
}
