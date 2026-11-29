package com.ganguydhrubo.aira.cap.phone.a11y

/** Whether the foreground becoming another package counts as "switched away". */
internal object AppSwitch {
    /** [byTarget]: the new foreground is in the target app's own task and was opened by it (such as sharing to another app), so the wording does not treat it as an interruption. */
    data class Switch(val packageName: String, val byTarget: Boolean)

    /**
     * Not counted as switched away: the system chooser, file/photo pickers, permission dialogs ([partOfTask]), and system settings pages that the target app opens in its own task
     * ([settingsPage], such as a city-picker page provided by system settings). Other apps in the target task
     * (including the preinstalled browser and app store) are still reported, but marked byTarget.
     * [sameTask] is checked only when the package names differ and it is not a chooser.
     * When the package names are the same only [otherCopy] is looked at: the same app installed twice (clone, work profile), and the top becoming the copy that is not the target, also counts as switched away.
     */
    fun switchedTo(
        target: String?,
        current: String?,
        sameTask: () -> Boolean,
        partOfTask: Set<String>,
        settingsPage: (String) -> Boolean,
        otherCopy: () -> Boolean = { false },
    ): Switch? {
        if (target != null && current == target) return if (otherCopy()) Switch(current, byTarget = false) else null
        if (target == null || current == null || current in partOfTask) return null
        if (!sameTask()) return Switch(current, byTarget = false)
        return if (settingsPage(current)) null else Switch(current, byTarget = true)
    }
}
