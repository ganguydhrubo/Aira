package com.ganguydhrubo.aira.core.cap.phone

/**
 * The "operating pace" resolved when a task starts: the global level + the per-app override list in settings (apps not overridden follow the global one).
 * Apps that built-in app knowledge marks careful are preset to [OperatingPace.HUMAN] when the list is first initialised (see the app settings side), and at run time only this resolution is looked at.
 */
class AppPacePlan(
    /** The global level (settings > when working > operating pace; when an evaluation hook set the level it is the hook's value and the overrides are empty). */
    val global: OperatingPace,
    /** Per-app overrides: package name -> level. */
    val overrides: Map<String, OperatingPace> = emptyMap(),
) {
    /** The actual level of [pkg]: the override if there is one, otherwise the global one; an unknown package name (null) is the global one. */
    fun of(pkg: String?): OperatingPace = overrides[pkg] ?: global

    /** Whether [pkg] limits browsing speed (screens counted, subject to the cap): looks only at what the user explicitly set to "human-like"; a global human-like does not bring the cap with it (consistent with the old version: the cap is only for careful apps). */
    fun capped(pkg: String?): Boolean = pkg != null && overrides[pkg] == OperatingPace.HUMAN

    /** All apps go "fast" (global fast and no slower override): the dwell can be turned off entirely ([AppPacing.Off]). */
    val allFast: Boolean get() = global == OperatingPace.FAST && overrides.values.all { it == OperatingPace.FAST }

    /** The pacing of stepping through apps in this task: with overrides it cannot be transformed whole by the global level, so the two sets of limits are unified and fast/slow is split per app. */
    fun appPacing(random: kotlin.random.Random = kotlin.random.Random.Default): AppPacing =
        if (allFast) AppPacing.Off else AppPacing.human(random)
}
