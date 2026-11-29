package com.ganguydhrubo.aira.core.screen.uistate

/**
 * An app installed under another user (a profile such as clone or work profile): [packageName] the package name, [userId] the id of that user (used to specify it when opening),
 * [userName] the name the system gave that user (follows the system language, not hard-coded; empty if unreadable).
 */
data class AppCopy(val packageName: String, val userId: Int, val userName: String) {
    /** The name listed for the model: "App name (another copy: that user's name)". */
    fun label(appLabel: String): String = "$appLabel (another copy: ${userName.ifBlank { "user $userId" }})"
}

/**
 * Which apps under other users can be opened for Aira, and the items listed. Pure logic, shared by the built-in helper (judging which users are usable) and Aira (listing, checking).
 *
 * Judging whether a user is usable (by Android's multi-user concepts, reading UserInfo and UserProperties from UserManager and the names the system gives the flags, not the user's name):
 * 1. Exclude first, whatever else is true: the user type has private; the system's flag names contain HIDDEN or PRIVATE; the system marks it hidden from other apps
 *    (profileApiVisibility of UserProperties); guest, demo, ephemeral, disabled (flag names GUEST / DEMO / EPHEMERAL / DISABLED,
 *    and when flag names cannot be read, the stock flag bits for these). Private-space kinds are never listed or opened, even if running and linked to the current user.
 * 2. Running and unlocked; not in quiet mode (a paused work profile is in quiet mode).
 * 3. Linked to the current user: the profile group (profileGroupId) is the same as the current user's, or the parent user (parentId) the system reports is the current user.
 * 4. And it can be seen to be a clone or work profile: the user type has clone, or the system's flag names contain CLONE, or UserProperties says it shares media with the parent,
 *    or it is the stock work profile type android.os.usertype.profile.MANAGED.
 * If any item cannot be read it counts as not satisfied: better to miss listing one than to touch data the user did not mean to show others.
 */
object AppCopies {
    // UserInfo.FLAG_* (stock values); used only when the system's flag names cannot be read
    const val FLAG_GUEST = 0x4
    const val FLAG_DISABLED = 0x40
    const val FLAG_QUIET_MODE = 0x80
    const val FLAG_EPHEMERAL = 0x100
    const val FLAG_DEMO = 0x200
    private const val EXCLUDED_FLAGS = FLAG_GUEST or FLAG_DISABLED or FLAG_EPHEMERAL or FLAG_DEMO
    private val EXCLUDED_NAMES = setOf("GUEST", "DEMO", "EPHEMERAL", "DISABLED")

    /** UserInfo.NO_PROFILE_GROUP_ID (that is UserHandle.USER_NULL): not in any profile group. */
    const val NO_PROFILE_GROUP = -10000
    const val TYPE_MANAGED = "android.os.usertype.profile.MANAGED"

    /**
     * A user read by the built-in helper: [flags] the UserInfo flags, [flagNames] the names the system gave those flags (UserInfo.flagsToString, including system custom ones;
     * null if unreadable), [type] the user type (null if unreadable), [profileGroupId] the profile group, [parentId] the parent user the system reports (null if none),
     * [running] is running, [unlocked] is unlocked, [quiet] is in quiet mode, [mediaShared] UserProperties.isMediaSharedWithParent,
     * [hidden] UserProperties marks it hidden from other apps; these two are null if unreadable.
     */
    data class User(
        val id: Int,
        val flags: Int,
        val type: String?,
        val profileGroupId: Int,
        val running: Boolean,
        val unlocked: Boolean = running,
        val quiet: Boolean = false,
        val mediaShared: Boolean? = null,
        val hidden: Boolean? = null,
        val flagNames: List<String>? = null,
        val parentId: Int? = null,
    )

    /** Why a user is usable or not; only [Copy] is usable. */
    enum class Verdict { Copy, Self, Private, Flags, Stopped, Locked, Quiet, NotLinked, NotCopy }

    fun verdict(u: User, current: Int, group: Int): Verdict {
        val type = u.type.orEmpty()
        val names = u.flagNames.orEmpty().map { it.uppercase() }
        return when {
            u.id == current -> Verdict.Self
            type.contains("private", ignoreCase = true) || u.hidden == true ||
                names.any { "HIDDEN" in it || "PRIVATE" in it } -> Verdict.Private
            (if (u.flagNames != null) names.any { it in EXCLUDED_NAMES } else u.flags and EXCLUDED_FLAGS != 0) -> Verdict.Flags
            !u.running -> Verdict.Stopped
            !u.unlocked -> Verdict.Locked
            u.quiet || u.flags and FLAG_QUIET_MODE != 0 || "QUIET_MODE" in names -> Verdict.Quiet
            !(u.profileGroupId == group && group != NO_PROFILE_GROUP) && u.parentId != current -> Verdict.NotLinked
            type.contains("clone", ignoreCase = true) || names.any { "CLONE" in it } || u.mediaShared == true || type == TYPE_MANAGED -> Verdict.Copy
            else -> Verdict.NotCopy
        }
    }

    /** The profile group the current user [current] is in; when the current user cannot be read or is in no group, it is itself. */
    fun groupOf(current: Int, users: List<User>): Int =
        users.firstOrNull { it.id == current }?.profileGroupId?.takeIf { it != NO_PROFILE_GROUP } ?: current

    /** Ids of the other users whose apps can be opened. */
    fun usable(current: Int, users: List<User>): List<Int> {
        val group = groupOf(current, users)
        return users.filter { verdict(it, current, group) == Verdict.Copy }.map { it.id }
    }

    /** One line for diagnostics: for each other user the id, flags (and the system's flag names), type, profile group, parent, judgement; without names or what is installed. */
    fun summary(current: Int, users: List<User>): String {
        val group = groupOf(current, users)
        val others = users.filter { it.id != current }
        val usable = others.count { verdict(it, current, group) == Verdict.Copy }
        if (others.isEmpty()) return "no other users"
        return "${others.size} other, $usable usable: " + others.joinToString("; ") { u ->
            "${u.id} flags=0x${Integer.toHexString(u.flags)}" + (u.flagNames?.let { " (${it.joinToString("|")})" } ?: "") +
                " type=${u.type ?: "?"} group=${u.profileGroupId}" + (u.parentId?.let { " parent=$it" } ?: "") +
                (if (!u.running) " stopped" else if (u.unlocked) " unlocked" else " locked") +
                " -> ${verdict(u, current, group).name.lowercase()}"
        }
    }

    /** A few items of a user in `dumpsys user`: the name the system gave the flags (in parentheses), the parent user (parentId). */
    data class Dumped(val flagNames: List<String>?, val parentId: Int?)

    private val DUMP_USER = Regex("""UserInfo\{(\d+):""")
    private val DUMP_PARENT = Regex("""parentId=(-?\d+)""")
    private val DUMP_FLAGS = Regex("""^\s*Flags:\s*-?\d+\s*\(([^)]*)\)""")

    /** Read `dumpsys user`: the flag names and parent user of each user (by id); null for those whose flag names cannot be read. Used when reflection cannot read the flag names. */
    fun parseDumpsys(output: String): Map<Int, Dumped> {
        val out = linkedMapOf<Int, Dumped>()
        var id: Int? = null
        for (line in output.lineSequence()) {
            val user = DUMP_USER.find(line)
            if (user != null) {
                val u = user.groupValues[1].toInt()
                id = u
                out[u] = Dumped(null, DUMP_PARENT.find(line)?.groupValues?.get(1)?.toInt())
                continue
            }
            val u = id ?: continue
            val flags = DUMP_FLAGS.find(line) ?: continue
            out[u] = out.getValue(u).copy(flagNames = flags.groupValues[1].split('|').map(String::trim).filter(String::isNotEmpty))
        }
        return out
    }

    /**
     * The other copies listed: [apps] the apps the current user can open (package name, display name), [users] the usable users (with names),
     * [packages] the packages installed under each user. Only those the current user also has installed are listed (matching the apps in the list), ordered as in [apps].
     */
    fun copies(apps: List<Pair<String, String>>, users: List<UserProfile>, packages: Map<Int, Set<String>>): List<AppCopy> =
        apps.flatMap { (pkg, _) ->
            users.filter { pkg in packages[it.id].orEmpty() }.map { AppCopy(pkg, it.id, it.name) }
        }
}
