package com.ganguydhrubo.aira.cap.phone.a11y

import com.ganguydhrubo.aira.cap.phone.shell.ShellService
import com.ganguydhrubo.aira.core.screen.uistate.AppCopies
import com.ganguydhrubo.aira.core.screen.uistate.AppCopy
import com.ganguydhrubo.aira.core.screen.uistate.AppProfiles
import com.ganguydhrubo.aira.core.screen.uistate.UserProfile
import com.ganguydhrubo.aira.shell.IAiraShell

/** Asks the built-in helper: another copy of an app that can be opened (installed in another user such as a clone or work profile). */
internal object AppCopyReader {
    /** The user Aira runs in: the original copy of the app is here; those in other users are another copy. */
    val myUser: Int get() = android.os.Process.myUid() / 100_000 // UserHandle.PER_USER_RANGE

    /**
     * The built-in helper judges which users' copies are usable (rules in [AppCopies]), then looks at what is installed in those users and matches it against the [apps] the current user can open;
     * names are taken from `pm list users` as the system gives them (following the system language). Null if it cannot be asked, and empty when there is no other copy.
     */
    fun read(shell: IAiraShell, apps: List<Pair<String, String>>): List<AppCopy>? {
        val ids = shell.appCopyUsers()?.getIntArray(ShellService.KEY_COPY_USERS) ?: return null
        if (ids.isEmpty()) return emptyList()
        val names = AppProfiles.parseUsers(shell.listUsers().orEmpty()).associate { it.id to it.name }
        val packages = ids.associateWith { AppProfiles.parsePackages(shell.listPackages(it) ?: return null) }
        return AppCopies.copies(apps, ids.map { UserProfile(it, names[it].orEmpty(), running = true) }, packages)
    }
}
