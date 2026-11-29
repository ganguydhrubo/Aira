package com.ganguydhrubo.aira.core.safety.gate

/** The target app cannot be restored to Aira's screen; the reason is handed to the model. */
class TargetAppRestoreFailed(val packageName: String, message: String) : Exception(message) {
    internal companion object { const val CODE = "target_app_restore_failed" }
}
