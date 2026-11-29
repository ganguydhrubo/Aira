package com.ganguydhrubo.aira.cap.phone.a11y

import com.ganguydhrubo.aira.settings.AppAccessStore

/**
 * What the three choices on the overlay mean when the user actively shares the screen of a disabled app:
 * 1 = allow sharing the screen only (the user can share actively later, while automatic reading and operating stay forbidden), 2 = allow this app (normal calls resume), 0/other = cancel sharing.
 * Returns whether to continue this share; on cancel the permission is untouched. Choosing "allow sharing only" does not lift the disable, and choosing "allow this app" clears the separate share permission.
 */
internal fun applyShareChoice(choice: Int, pkg: String, store: AppAccessStore): Boolean = when (choice) {
    1 -> { store.setShareAllowed(pkg, true); true }
    2 -> { store.setBlocked(pkg, false); true }
    else -> false
}
