package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.screen.uistate.PlacePace
import kotlin.random.Random

/**
 * "Operating pace" in settings: whether operating in apps is fast or human-like. The gestures themselves (pause before touch-down, hold time, landing offset, arc) are human-like in all three, see [GesturePacing].
 *
 * - [FAST]: no extra pause between actions, typing writes the whole text at once, no screen cap (the earlier behaviour);
 * - [STANDARD] (default): typing comes out piece by piece, with a short pause between actions (about 0.5-1.2 seconds on the same screen, about 1-2 seconds on a new screen),
 *   and apps that limit browsing speed follow the slow set (longer pauses, reading by character count, a screen cap, slower typing);
 * - [HUMAN]: all apps follow the slow set of dwell and typing; the screen cap still applies only to apps that limit browsing speed.
 *
 * The global level and the per-app override ([AppPacePlan]) together decide each app's actual pacing.
 */
enum class OperatingPace {
    FAST, STANDARD, HUMAN;

    /** The pacing of stepping through apps for this task (the way it is when there is no per-app override; with an override see [AppPacePlan]). */
    fun appPacing(random: Random = Random.Default): AppPacing = when (this) {
        FAST -> AppPacing.Off
        STANDARD -> AppPacing.human(random)
        HUMAN -> AppPacing.human(random, limits = AppPacing.Limits.CAREFUL)
    }

    /** Which pacing to use in apps at this level (dwell and typing; see [AppTempo]). */
    val tempo: AppTempo
        get() = when (this) {
            FAST -> AppTempo.FAST
            STANDARD -> AppTempo.NORMAL
            HUMAN -> AppTempo.CAREFUL
        }

    /** The typing pacing in apps whose app knowledge says [pace]. */
    fun typing(pace: PlacePace, random: Random = Random.Default): TypingPacing = when {
        this == FAST -> TypingPacing.Instant
        this == HUMAN || pace == PlacePace.CAREFUL -> TypingPacing.human(random, TypingPacing.Limits.CAREFUL)
        else -> TypingPacing.human(random)
    }

    /** The typing pacing in apps that follow the [tempo] pacing (fast writes at once, careful types more slowly). */
    fun typing(tempo: AppTempo, random: Random = Random.Default): TypingPacing = when (tempo) {
        AppTempo.FAST -> TypingPacing.Instant
        AppTempo.CAREFUL -> TypingPacing.human(random, TypingPacing.Limits.CAREFUL)
        AppTempo.NORMAL -> TypingPacing.human(random)
    }

    /** The typing pacing in apps at this level (fast writes at once, human-like/careful is slower; the level after a per-app override uses it). */
    fun typing(random: Random = Random.Default): TypingPacing = typing(tempo, random)

    companion object {
        val DEFAULT = STANDARD

        /** The saved name (case ignored); null if it cannot be recognised. */
        fun parse(value: String?): OperatingPace? = entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) }
    }
}
