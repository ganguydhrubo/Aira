package com.ganguydhrubo.aira.core.safety.gate

/** A lock-screen cycle happened while waiting: the prepared screen-writing action was planned on the old screen, so read the current screen again before deciding what to do. */
class ScreenRecoveryRequired : Exception()
