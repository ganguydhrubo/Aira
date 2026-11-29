package com.ganguydhrubo.aira.cap.phone.shell

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import com.ganguydhrubo.aira.core.screen.uistate.AppCopies
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.TAG
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.PER_USER_RANGE
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.START_OK
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.START_IN_USE_ON_MAIN
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.START_NOT_FOUND
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.START_ERROR
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.START_OK_COLD_IGNORED
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.START_INVALID_LINK
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.START_IN_USE_BY_OTHER
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.PROFILE_API_VISIBILITY_HIDDEN
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.TASK_INFO
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.USER_CURRENT
import com.ganguydhrubo.aira.cap.phone.shell.ShellService.Companion.sameCopy

// Helper service: launching apps, cloned apps and multiple users, Aira's own pages
/**
 * Launches [packageName] in the copy of user [userId] (see [startApp]); occupancy looks only at this copy (package name + user).
 * When [userId] is Aira's own user it launches as before (USER_CURRENT, the entry the package manager gives); for other users first look up the launch entry in that user,
 * then launch as that user, and when the interface is unavailable fall back to `am start --user`.
 */
internal fun ShellService.start(displayId: Int, packageName: String, userId: Int): Int = synchronized(launchLock) {
    if (!ownDisplay(displayId)) return START_ERROR
    try {
        if (inUseOnMainScreen(packageName, userId)) return START_IN_USE_ON_MAIN
        if (onOtherOwnDisplay(listOf(packageName), displayId, userId)) return START_IN_USE_BY_OTHER
    } catch (t: Throwable) {
        // When the main screen state cannot be seen clearly it is better not to launch than to risk disturbing the user
        Log.e(TAG, "cannot inspect main-screen tasks", t)
        return START_ERROR
    }
    // The task left by the last task is still behind the main screen: move it all back and continue on that page, instead of opening a new one from scratch
    if (resumeKept(displayId, packageName, userId)) return START_OK
    val intent = launchIntent(packageName, userId) ?: return START_NOT_FOUND
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
    // For a copy in another user go first through the launcher's open-icon path: on some systems a copy launched by a program first asks "which one to open with", and the launcher path does not ask
    val component = intent.component
    if (userId != myUser && component != null && startAsLauncher(component, userId, options)) return START_OK
    val ok = try {
        val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
        // (caller, callingPackage, callingFeatureId, intent, resolvedType, resultTo, resultWho,
        //  requestCode, flags, profilerInfo, options, userId)
        val result = start.invoke(
            taskManager, null, ShellContext.SHELL_PACKAGE, null, intent, null, null, null,
            0, 0, null, options, if (userId == myUser) USER_CURRENT else userId,
        ) as Int
        if (result < 0) Log.w(TAG, "startActivityAsUser($packageName, user $userId) -> $result")
        result >= 0
    } catch (t: Throwable) {
        Log.w(TAG, "startActivityAsUser unavailable, falling back to am start", t)
        val component = intent.component?.flattenToShortString() ?: return START_NOT_FOUND
        val user = if (userId == myUser) emptyArray() else arrayOf("--user", "$userId")
        exec("am", "start", *user, "--display", "$displayId", "-n", component) == 0
    }
    if (ok) START_OK else START_ERROR
}

/**
 * Opens the launch page [component] in another user's copy [userId] the way a launcher does: ILauncherApps.startActivityAsUser (the interface behind LauncherApps.startMainActivity),
 * with the same [options] (launch onto Aira's display). The system there checks by the caller whether that user can be touched: shell has the cross-user permission,
 * and the package name matches its own uid. Returns false when the interface is absent or refused (throws), and the caller switches to startActivityAsUser.
 */
internal fun ShellService.startAsLauncher(component: ComponentName, userId: Int, options: Bundle): Boolean = try {
    val la = launcherApps ?: throw IllegalStateException("no launcherapps service")
    val user = UserHandle.getUserHandleForUid(userId * PER_USER_RANGE)
    // From Android 11: (caller, callingPackage, callingFeatureId, component, sourceBounds, opts, user); earlier ones have no callingFeatureId
    val m = la.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size in 6..7 && ComponentName::class.java in it.parameterTypes }
    val args: Array<Any?> = if (m.parameterTypes.size == 7) arrayOf(null, ShellContext.SHELL_PACKAGE, null, component, null, options, user)
    else arrayOf(null, ShellContext.SHELL_PACKAGE, component, null, options, user)
    m.invoke(la, *args)
    true
} catch (t: Throwable) {
    Log.w(TAG, "launcher-style start of ${component.flattenToShortString()} in user $userId failed", t)
    false
}

/**
 * The intent used to open [packageName]: in Aira's own user it is the entry the package manager gives; in other users look up that user's launch page
 * (hidden interface queryIntentActivitiesAsUser, if that fails ask `cmd package query-activities --user`). Null if not found.
 */
@SuppressLint("PrivateApi")
internal fun ShellService.launchIntent(packageName: String, userId: Int): Intent? {
    if (userId == myUser) return context.packageManager.getLaunchIntentForPackage(packageName)
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
    val found = try {
        val pm = context.packageManager
        val m = pm.javaClass.getMethod("queryIntentActivitiesAsUser", Intent::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        (m.invoke(pm, query, 0, userId) as List<*>).filterIsInstance<ResolveInfo>().map { it.activityInfo.packageName to it.activityInfo.name }
    } catch (t: Throwable) {
        Log.w(TAG, "queryIntentActivitiesAsUser failed, asking the package service", t)
        val args = ActivityQuery.args(Intent.ACTION_MAIN, category = Intent.CATEGORY_LAUNCHER, packageName = packageName, user = "$userId")
        sh(*args.toTypedArray()).takeIf { it.first == 0 }?.second?.let(ActivityQuery::parse)
    }
    val (pkg, cls) = found?.firstOrNull { it.first == packageName } ?: return null
    return Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(pkg, cls))
}

/** Whether any of these packages has a task on Aira's other display (not [displayId]): that is an app another task is using. When [userId] is not null only the copy in that user is looked at. */
internal fun ShellService.onOtherOwnDisplay(packages: Collection<String>, displayId: Int, userId: Int? = null): Boolean {
    val others = synchronized(displays) { displays.keys.toSet() } - displayId
    if (others.isEmpty()) return false
    val displayField = TASK_INFO.getField("displayId")
    return allTasks().any { t -> displayField.getInt(t) in others && packages.any { isCopy(t, it, userId) } }
}

/** The task is [packageName]'s copy in user [userId] (rules in [sameCopy]). */
internal fun ShellService.isCopy(task: Any, packageName: String, userId: Int?): Boolean =
    sameCopy(packagesOf(task), runCatching { TASK_INFO.getField("userId").getInt(task) }.getOrNull(), packageName, userId)

/** [restartApp] acts on the copy in user [userId]: only this copy's tasks are looked at and only the processes in that user are ended; the other copy installed in other users is left alone. */
internal fun ShellService.restart(displayId: Int, packageName: String, userId: Int): Int = synchronized(launchLock) {
    // A display not built by us (the main screen included) is never touched, and the process is never ended first
    if (!ownDisplay(displayId)) return START_ERROR
    val decision = try {
        // Another task is using it on Aira's other display: never end its process
        if (onOtherOwnDisplay(listOf(packageName), displayId, userId)) return START_IN_USE_BY_OTHER
        // To start from scratch: the copy left behind the main screen by the last task is one Aira left itself, so close it first, it is not the user's state
        dropKept(packageName, userId)
        val displayField = TASK_INFO.getField("displayId")
        val taskDisplays = allTasks().filter { isCopy(it, packageName, userId) }.map { displayField.getInt(it) }
        ColdStart.decide(taskDisplays, displayId, inUseOnMainScreen(packageName, userId))
    } catch (t: Throwable) {
        Log.e(TAG, "cannot inspect tasks", t)
        return START_ERROR
    }
    if (launchIntent(packageName, userId) == null) return START_NOT_FOUND
    when (decision) {
        ColdStart.IN_USE -> START_IN_USE_ON_MAIN
        ColdStart.WARM -> start(displayId, packageName, userId).let { if (it == START_OK) START_OK_COLD_IGNORED else it }
        ColdStart.RESTART -> {
            val user = if (userId == myUser) "current" else "$userId"
            if (exec("am", "force-stop", "--user", user, packageName) != 0) return START_ERROR
            start(displayId, packageName, userId)
        }
    }
}

/**
 * The users of this phone, read through stock Android's UserInfo / UserProperties (hidden interface by reflection): flags, type, profile group, whether running, quiet mode,
 * whether sharing media with the current user, whether hidden from other apps. Null if the user list cannot be read; a single item that cannot be read is left empty (counted as not satisfied, see [AppCopies]).
 */
@SuppressLint("PrivateApi")
internal fun ShellService.users(): List<AppCopies.User>? {
    val um = runCatching { context.getSystemService(UserManager::class.java) }.getOrNull()
        ?: UserManager::class.java.getMethod("get", Context::class.java).invoke(null, context) as UserManager
    val list = (runCatching { um.javaClass.getMethod("getAliveUsers").invoke(um) }.getOrNull()
        ?: runCatching { um.javaClass.getMethod("getUsers").invoke(um) }.getOrNull()) as? List<*> ?: return null
    val info = Class.forName("android.content.pm.UserInfo")
    // The names the system itself gives the flags (the same UserInfo.flagsToString dumpsys user uses, including system-defined flags); when reflection fails read dumpsys user
    val flagsToString = runCatching { info.getMethod("flagsToString", Int::class.javaPrimitiveType) }.getOrNull()
    val dumped by lazy { sh("dumpsys", "user").takeIf { it.first == 0 }?.second?.let(AppCopies::parseDumpsys).orEmpty() }
    return list.filterNotNull().map { u ->
        val id = info.getField("id").getInt(u)
        val flags = info.getField("flags").getInt(u)
        val handle = UserHandle.getUserHandleForUid(id * PER_USER_RANGE)
        val props = runCatching { um.javaClass.getMethod("getUserProperties", UserHandle::class.java).invoke(um, handle) }.getOrNull()
        fun prop(name: String): Any? = props?.let { p -> runCatching { p.javaClass.getMethod(name).invoke(p) }.getOrNull() }
        val names = flagsToString?.let { m -> runCatching { (m.invoke(null, flags) as? String)?.let(::flagNames) }.getOrNull() }
            ?: dumped[id]?.flagNames
        val group = runCatching { info.getField("profileGroupId").getInt(u) }.getOrDefault(AppCopies.NO_PROFILE_GROUP)
        val running = runCatching { um.isUserRunning(handle) }.getOrDefault(false)
        AppCopies.User(
            id = id,
            flags = flags,
            type = runCatching { info.getField("userType").get(u) as? String }.getOrNull(),
            profileGroupId = group,
            running = running,
            unlocked = running && runCatching { um.isUserUnlocked(handle) }.getOrDefault(false),
            quiet = runCatching { um.isQuietModeEnabled(handle) }.getOrDefault(false),
            mediaShared = prop("isMediaSharedWithParent") as? Boolean,
            hidden = (prop("getProfileApiVisibility") as? Int)?.let { it == PROFILE_API_VISIBILITY_HIDDEN },
            flagNames = names,
            // parentId in dumpsys is the profile group (written only when it is neither itself nor "not in a group"); if read it is brought along
            parentId = group.takeIf { it != id && it != AppCopies.NO_PROFILE_GROUP } ?: if (flagsToString == null) dumped[id]?.parentId else null,
        )
    }
}

/** The result of flagsToString (such as "CLONED_PROFILE|FULL|INITIALIZED", some versions carry curly braces) split into names. */
internal fun ShellService.flagNames(s: String): List<String> = s.trim('{', '}', ' ').split('|', ' ', ',').map(String::trim).filter(String::isNotEmpty)

/**
 * Opens Aira's compatibility self-check page ([SystemIntents.OWN_PAGE_CLASS]) onto this display with shell identity, the same path as [startApp]
 * (startActivityAsUser with setLaunchDisplayId, falling back to `am start --display`). That page is open only to callers holding INTERACT_ACROSS_USERS_FULL
 * (shell has it, ordinary apps do not); a shell launch is not subject to the background launch restriction. The package name must be Aira's own, and no other component is ever opened.
 */
internal fun ShellService.startOwnPage(displayId: Int, intent: Intent): Int {
    val component = intent.component ?: return START_INVALID_LINK
    val mine = runCatching { context.packageManager.getPackagesForUid(allowedUid)?.toList() }.getOrNull().orEmpty()
    // Only Aira can call this service; check the package name once more (when Aira's package name cannot be found only the class name is accepted)
    if (component.className != SystemIntents.OWN_PAGE_CLASS || (mine.isNotEmpty() && component.packageName !in mine)) return START_INVALID_LINK
    // Open a fresh page every time: the old page is cleared together with its task, and the new one is certainly on top of Aira's display
    val page = Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
    val ok = try {
        val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
        val result = start.invoke(
            taskManager, null, ShellContext.SHELL_PACKAGE, null, page, null, null, null,
            0, 0, null, options, USER_CURRENT,
        ) as Int
        if (result < 0) Log.w(TAG, "startActivityAsUser(own page) -> $result")
        result >= 0
    } catch (t: Throwable) {
        Log.w(TAG, "startActivityAsUser unavailable, falling back to am start", t)
        exec("am", "start", "--display", "$displayId", "--activity-clear-task", "-n", component.flattenToShortString()) == 0
    }
    return if (ok) START_OK else START_ERROR
}

/**
 * The pages that can take [intent], (package name, full class name). When the system interface cannot be queried on this side, ask the system service instead (see [ActivityQuery]); null if neither works.
 * [type] is the data type of the intent (must be given separately in the command).
 */
internal fun ShellService.activitiesFor(intent: Intent, type: String?): List<Pair<String, String>>? = try {
    context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName to it.activityInfo.name }
} catch (t: Throwable) {
    Log.w(TAG, "queryIntentActivities failed, asking the package service", t)
    val args = ActivityQuery.args(intent.action!!, type, intent.dataString, intent.categories?.firstOrNull(), intent.`package`)
    sh(*args.toTypedArray()).takeIf { it.first == 0 }?.second?.let(ActivityQuery::parse)
        .also { if (it == null) Log.e(TAG, "cannot resolve ${intent.action}") }
}

internal fun ShellService.packagesOf(task: Any): List<String> = listOf("baseActivity", "topActivity").mapNotNull {
    (TASK_INFO.getField(it).get(task) as? ComponentName)?.packageName
}
