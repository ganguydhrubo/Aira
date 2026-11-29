package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.device.access.AppAccessDenied

/** The best-effort fallback of screen reading must not downgrade a permission denial to no content. */
internal fun Exception.rethrowAppAccess() {
    if (this is AppAccessDenied) throw this
}

/** An ordinary collection failure may degrade; a permission denial and cancellation must go back to the caller. */
internal suspend inline fun <T> screenAttempt(body: () -> T): T? = try {
    body()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    e.rethrowAppAccess()
    null
}
