package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr

/** The most tasks that can run at the same time right now; [reason] says why only one is possible (shown on the settings page), empty when there is no limit. */
data class ParallelLimit(val max: Int, val reason: String?)

/**
 * Decide how many tasks run in parallel by device capability: each virtual screen needs independent focus (Android 14+); low-memory devices do not run in parallel;
 * if building a second screen failed in this run, do not try again; otherwise follow the user's limit, bounded to 1-3.
 */
object ParallelCapability {
    const val MIN_SDK = 34
    const val DEFAULT_MAX = 2
    private const val MAX = 3
    val SECOND_DISPLAY_FAILED: String get() = tr(R.string.parallel_second_display_failed)

    fun detect(sdk: Int, lowRam: Boolean, userMax: Int, secondDisplayFailed: Boolean): ParallelLimit = when {
        sdk < MIN_SDK -> ParallelLimit(1, tr(R.string.parallel_needs_14))
        lowRam -> ParallelLimit(1, tr(R.string.parallel_low_ram))
        secondDisplayFailed -> ParallelLimit(1, SECOND_DISPLAY_FAILED)
        else -> ParallelLimit(userMax.coerceIn(1, MAX), null)
    }
}
