package com.ganguydhrubo.aira.task.ui

import com.ganguydhrubo.aira.settings.DeviceAccessConfig

/** The battery policy the system gives Aira. When restricted, both alarms and the foreground service may be blocked, and a plan may not run at its time. */
internal enum class PlanBatteryPolicy { Restricted, Managed, Unrestricted, Unknown }

/**
 * Whether the phone steps in a scheduled task can unlock by themselves on the lock screen (the mechanism of #852: a scheduled task can unlock if either the local or the remote switch is on,
 * the local switch takes priority; when neither is on the phone steps wait for the user to unlock).
 */
internal enum class PlanUnlockReadiness {
    /** The switch is on; if a lock screen password is set, the credential is also saved. */
    Ready,
    /** The switch is on, but a lock screen password is set and no credential is saved: it will fail to unlock at the time and turn to waiting for the user to unlock. */
    NeedsCredential,
    /** Disabled after the last unlock failure; the user must check the credential again. */
    Blocked,
    /** Neither switch is on: phone steps wait for the user to unlock; reminder, web and sandbox steps are not affected. */
    Off,
}

/** The three conditions for whether a plan can run on time with the screen off. It only reads the system and settings and changes nothing. */
internal data class ScreenOffReadiness(
    val exactAlarm: Boolean,
    val battery: PlanBatteryPolicy,
    val unlock: PlanUnlockReadiness,
)

/** Judged by the routing actually used when the task runs: if the local switch is on use local, otherwise look at the remote switch (see RunPhoneStage.assembleGate). */
internal fun unlockReadiness(config: DeviceAccessConfig, deviceSecure: Boolean): PlanUnlockReadiness {
    if (!config.localEnabled && !config.enabled) return PlanUnlockReadiness.Off
    val blocked = if (config.localEnabled) config.localBlocked else config.blocked
    return when {
        blocked -> PlanUnlockReadiness.Blocked
        deviceSecure && config.kind == null -> PlanUnlockReadiness.NeedsCredential
        else -> PlanUnlockReadiness.Ready
    }
}
