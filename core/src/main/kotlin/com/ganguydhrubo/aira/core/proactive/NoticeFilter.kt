package com.ganguydhrubo.aira.core.proactive

/** The conclusion of [NoticeFilter.decide]: keep, or why it is dropped. */
enum class NoticeDecision {
    Keep,
    /** Not among the apps the user ticked. */
    NotWhitelisted,
    /** Aira's own notifications (all kinds of installs), not accepted even if ticked. */
    SelfPackage,
    /** An app disabled in "app access". */
    AppBlocked,
    Ongoing,
    GroupSummary,
    ForegroundService,
    NotClearable,
    /** Categories such as progress, playback controls, background services, incoming calls, alarms, navigation, stopwatch. */
    Category,
    /** Both title and body are empty. */
    Blank,
    /** Authentication secrets must never reach the inbox, journal or models. */
    AuthenticationSecret,
}

/**
 * Notification filter: a pure function, first looks at the package name (whitelist → itself → disabled in app access), then at the notification's features, and finally whether there is any content.
 * The package-name step ([decidePackage]) is done before reading the notification content: a notification not in the whitelist is not even read.
 */
object NoticeFilter {
    const val SELF_PREFIX = "com.ganguydhrubo.aira"
    const val TITLE_MAX = 200
    const val TEXT_MAX = 2_000
    const val MESSAGES_MAX = 20

    /** Categories not accepted (values the same as android.app.Notification.CATEGORY_*). */
    val DROPPED_CATEGORIES = setOf("progress", "transport", "service", "call", "alarm", "navigation", "stopwatch")

    /** Aira's own packages: release, .dev, .dev.test and so on all count. */
    fun isSelf(packageName: String): Boolean = packageName.startsWith(SELF_PREFIX)

    /** The package-name-only step; [blocked] are the package names disabled in "app access". */
    fun decidePackage(packageName: String, whitelist: Set<String>, blocked: Set<String>): NoticeDecision = when {
        packageName !in whitelist -> NoticeDecision.NotWhitelisted
        isSelf(packageName) -> NoticeDecision.SelfPackage
        packageName in blocked -> NoticeDecision.AppBlocked
        else -> NoticeDecision.Keep
    }

    /** The conclusion for the whole record. [record] should already have passed [sanitize]; a title with only control characters also counts as empty. */
    fun decide(record: NoticeRecord, whitelist: Set<String>, blocked: Set<String>): NoticeDecision {
        val byPackage = decidePackage(record.packageName, whitelist, blocked)
        if (byPackage != NoticeDecision.Keep) return byPackage
        return when {
            LearnText.sensitive(listOf(record.title, record.text, record.messages.joinToString(" ") { it.text }).joinToString(" ")) -> NoticeDecision.AuthenticationSecret
            record.ongoing -> NoticeDecision.Ongoing
            record.groupSummary -> NoticeDecision.GroupSummary
            record.foregroundService -> NoticeDecision.ForegroundService
            !record.clearable -> NoticeDecision.NotClearable
            record.category in DROPPED_CATEGORIES -> NoticeDecision.Category
            record.title.isBlank() && record.text.isBlank() -> NoticeDecision.Blank
            else -> NoticeDecision.Keep
        }
    }

    /** Cleaning: removes control characters, bidirectional text controls and invisible format characters, merges whitespace into one space, cuts by length; for messages only the latest [MESSAGES_MAX] are kept. */
    fun sanitize(record: NoticeRecord): NoticeRecord = record.copy(
        title = clean(record.title, TITLE_MAX),
        conversationTitle = record.conversationTitle?.let { clean(it, TITLE_MAX) }?.ifBlank { null },
        text = clean(record.text, TEXT_MAX),
        messages = record.messages
            .map { m -> m.copy(sender = m.sender?.let { clean(it, TITLE_MAX) }?.ifBlank { null }, text = clean(m.text, TEXT_MAX)) }
            .filter { it.text.isNotBlank() }
            .takeLast(MESSAGES_MAX),
    )

    private val BIDI = Regex("[\\u202A-\\u202E\\u2066-\\u2069\\u200E\\u200F\\u061C]")
    // Invisible format characters: soft hyphen, Mongolian vowel separator, word joiner up to invisible operators. Placed inside an end marker they make it not look like a marker;
    // removed before whitespace is merged, together with the bidirectional controls (U+180E still counts as a space on some platforms). U+200C / U+200D are not removed: emoji and some scripts need them
    private val INVISIBLE = Regex("[\\u00AD\\u180E\\u2060-\\u2064]")
    // (?U) is not used: Android's built-in regex engine (ICU) does not accept this flag and throws as soon as it loads; here the Unicode whitespace classes are listed directly,
    // so the desktop JVM and Android give the same result. \p{Z} is all kinds of spaces and line/paragraph separators, plus the zero-width space and BOM.
    private val SPACES = Regex("[\\s\\p{Z}\\u200B\\uFEFF]+")

    internal fun clean(s: String, max: Int): String {
        val noControl = buildString(s.length) { s.forEach { append(if (Character.isISOControl(it)) ' ' else it) } }
        val collapsed = SPACES.replace(INVISIBLE.replace(BIDI.replace(noControl, ""), ""), " ").trim()
        return cap(collapsed, max)
    }

    /**
     * The app's display name, tidied before being shown to the model. The name is written by the installed app itself in its package (third-party text), yet we write it outside the untrusted markers
     * as our own label: it is cleaned, cut to [APP_NAME_MAX] characters, and symbols that could build markers or structure are removed (angle brackets, square brackets, braces, quotes, backticks,
     * colons, commas, semicolons). This only keeps it from building the format of our input, it does not make it trusted — the words in the name are still there.
     */
    fun appName(raw: String): String =
        clean(buildString(raw.length) { for (ch in raw) append(if (ch in APP_NAME_MARKUP) ' ' else ch) }, APP_NAME_MAX)

    /** Same as above; if it is empty after tidying (the name was all symbols) [packageName] stands in, so no empty label is left. */
    fun appName(raw: String, packageName: String): String = appName(raw).ifEmpty { packageName }

    const val APP_NAME_MAX = 40
    // Compared character by character, no regex: this class is loaded for every notification, Android's built-in regex engine is fussier about syntax than the desktop JVM (see the comment on SPACES below),
    // and a form that is fine on the desktop may throw as soon as it loads on the phone
    private const val APP_NAME_MARKUP = "<>[]{}\"'`:\uff1a,\uff0c;\uff1b"

    /** Cuts to within [max] UTF-16 units without splitting a surrogate pair in half. */
    internal fun cap(s: String, max: Int): String {
        if (s.length <= max) return s
        val end = if (Character.isHighSurrogate(s[max - 1])) max - 1 else max
        return s.substring(0, end)
    }
}
