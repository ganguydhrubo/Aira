package com.ganguydhrubo.aira.core.cap.phone

/**
 * Which pacing an app actually follows in a task: the result resolved from the global level of "operating pace" in settings and the per-app override
 * (see [OperatingPace] and the per-app list in app settings). Kept apart from the two-state [com.ganguydhrubo.aira.core.screen.uistate.PlacePace] in app knowledge:
 * knowledge only says "this app limits browsing speed" ([AppTempo.CAREFUL]), and has no "fast" - fast comes from the user's settings.
 */
enum class AppTempo {
    /** Fast: no dwell between actions in this app, typing written at once, no screen cap. */
    FAST,
    /** Standard: a short pause on the same screen, a slightly longer one when changing screens, typing piece by piece. */
    NORMAL,
    /** Human-like/limits browsing speed: longer dwell, reading by character count, slower typing. */
    CAREFUL;

    companion object {
        /** The pace value in the head of app knowledge (`careful`; if not written or not recognised it is [NORMAL]). */
        fun of(value: String?): AppTempo = if (value == "careful") CAREFUL else NORMAL
    }
}
