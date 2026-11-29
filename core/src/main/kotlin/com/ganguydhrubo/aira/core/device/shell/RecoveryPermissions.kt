package com.ganguydhrubo.aira.core.device.shell

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Runs a command as the shell user through the paired wireless debugging connection and returns its output. Throws if the connection is down. */
fun interface ShellCommandRunner {
    suspend fun exec(command: String): String
}

/**
 * Several phone-operation capabilities: on by default (Aira adds them itself when a connection is usable), all can be turned off in settings, and all are taken back on unpairing.
 * [RestoreAfterReboot] and [AutoWirelessDebugging] use the same authorisation to modify system settings (both only used to turn on wireless debugging),
 * and it is taken back only when both are turned off.
 */
enum class RecoveryCapability {
    Accessibility, BatteryWhitelist, RestoreAfterReboot,
    /** When the built-in helper has to be restarted and wireless debugging is off, turn it on for the user (see [WirelessDebuggingAutoOn]). */
    AutoWirelessDebugging;

    /** Needs the authorisation to modify system settings. */
    val writesSecureSettings: Boolean get() = this == RestoreAfterReboot || this == AutoWirelessDebugging
}

/**
 * Two things are recorded separately for each capability: [applied] is what Aira has already turned on in the system for the user and is in effect now;
 * [declined] is what the user turned off by hand, which is no longer turned on automatically afterwards. If neither side has it, it is "untouched" and on by default.
 */
data class RecoveryConsent(
    val applied: Set<RecoveryCapability> = emptySet(),
    val declined: Set<RecoveryCapability> = emptySet(),
) {
    /** Whether the user wants this item: if not turned off by hand, they want it (what the switch shows). */
    fun wants(c: RecoveryCapability): Boolean = c !in declined

    fun isApplied(c: RecoveryCapability): Boolean = c in applied

    /** The items the user wants but that are not in effect yet: added as soon as a connection is usable. */
    val pending: List<RecoveryCapability> get() = RecoveryCapability.entries.filter { wants(it) && !isApplied(it) }

    fun chose(c: RecoveryCapability, on: Boolean): RecoveryConsent = copy(declined = if (on) declined - c else declined + c)

    fun withApplied(c: RecoveryCapability, on: Boolean): RecoveryConsent = copy(applied = if (on) applied + c else applied - c)
}

interface RecoveryConsentStore {
    val consent: StateFlow<RecoveryConsent>
    fun save(consent: RecoveryConsent)
}

sealed interface PermissionResult {
    data object Done : PermissionResult
    /** Phone operation is not set up yet, and there is no usable connection. */
    data object NoRunner : PermissionResult
    data class Failed(val detail: String) : PermissionResult
}

/** The shell commands for these capabilities (the original's pm / cmd deviceidle / settings forms). */
object PermissionCommands {
    const val WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"
    const val READ_ACCESSIBILITY = "settings get secure enabled_accessibility_services"
    const val EXIT_MARK = "__aira_exit="

    fun accessibilityService(pkg: String): String {
        // The package name (applicationId) may carry a suffix (a side-by-side install) while the service class is still in the app's namespace: when the package name is a prefix of the class name use the short form, otherwise write the full class name
        val service = "com.ganguydhrubo.aira.a11y.AiraAccessibilityService"
        return "$pkg/${if (service.startsWith("$pkg.")) service.removePrefix(pkg) else service}"
    }
    fun grantWriteSecureSettings(pkg: String) = "pm grant $pkg $WRITE_SECURE_SETTINGS"
    fun revokeWriteSecureSettings(pkg: String) = "pm revoke $pkg $WRITE_SECURE_SETTINGS"
    fun whitelistAdd(pkg: String) = "cmd deviceidle whitelist +$pkg"
    fun whitelistRemove(pkg: String) = "cmd deviceidle whitelist -$pkg"

    /** Write back the whole accessibility service list. If it is empty, delete the item and turn off the master switch, so that an empty string is not left behind. */
    fun writeAccessibility(list: String): List<String> =
        if (list.isEmpty()) listOf("settings delete secure enabled_accessibility_services", "settings put secure accessibility_enabled 0")
        else listOf("settings put secure enabled_accessibility_services ${quote(list)}", "settings put secure accessibility_enabled 1")

    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /** The exec service cannot get the exit code: add a marker line at the end of the output. When pm or cmd fails it often writes just one line into the output, so one cannot look only at whether there is output. */
    fun checked(command: String): String = "$command 2>&1; echo $EXIT_MARK\$?"

    fun exitCode(output: String): Int? =
        output.lineSequence().map { it.trim() }.lastOrNull { it.startsWith(EXIT_MARK) }?.removePrefix(EXIT_MARK)?.toIntOrNull()
}

/** `enabled_accessibility_services` is colon-separated component names; a component name is written either "package/.Class" or "package/FullClass". */
object AccessibilityList {
    fun entries(raw: String?): List<String> {
        val v = raw?.trim().orEmpty()
        if (v == "null") return emptyList() // `settings get` prints null for an item never written
        return v.split(':').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun contains(raw: String?, component: String): Boolean = entries(raw).any { same(it, component) }

    fun with(raw: String?, component: String): String {
        val list = entries(raw)
        return (if (list.any { same(it, component) }) list else list + component).joinToString(":")
    }

    fun without(raw: String?, component: String): String = entries(raw).filterNot { same(it, component) }.joinToString(":")

    private fun same(a: String, b: String) = expand(a) == expand(b)

    private fun expand(c: String): String {
        if ('/' !in c) return c
        val pkg = c.substringBefore('/')
        val cls = c.substringAfter('/')
        return if (cls.startsWith('.')) "$pkg/$pkg$cls" else c
    }
}

/**
 * Turns these capabilities on or takes them back per the user's choice. All need the paired connection (shell user) to change system settings, and [runner] null means there is no usable connection yet.
 * The user's choice ([RecoveryConsent.declined]) and whether it is in effect in the system ([RecoveryConsent.applied]) are recorded separately:
 * a choice to turn on is recorded first even when there is no connection, and [applyPending] adds it later; when a command fails both stay as they were, and the UI shows it truthfully.
 * The entry points run in series, so automatic adding and the user flipping a switch do not interleave.
 */
class RecoveryPermissions(
    private val runner: () -> ShellCommandRunner?,
    private val store: RecoveryConsentStore,
    private val packageName: String,
    /** The user paused Aira (reads the persisted pause flag): during the pause no item is turned on automatically, and accessibility is not added back. */
    private val paused: () -> Boolean = { false },
) {
    private val lock = Mutex()
    private val _autoFailed = MutableStateFlow<Set<RecoveryCapability>>(emptySet())

    /** The items that did not succeed when added automatically (the user is not disturbed; it is just said in one line under that item on the settings page); removed once they succeed later. */
    val autoFailed: StateFlow<Set<RecoveryCapability>> = _autoFailed.asStateFlow()

    /** The user flips a switch: turning on executes directly with no more confirmation; turning off takes it back at once and records "turned off by the user by hand". */
    suspend fun set(capability: RecoveryCapability, on: Boolean): PermissionResult = lock.withLock {
        val now = store.consent.value
        val shell = runner()
        if (shell == null) {
            return@withLock when {
                // Record that it is wanted first, and add it automatically when a connection is usable; the UI prompts to finish setup first
                on -> PermissionResult.NoRunner.also { store.save(now.chose(capability, true)) }
                // Never took effect, so there is nothing to take back
                !now.isApplied(capability) -> PermissionResult.Done.also { store.save(now.chose(capability, false)) }
                else -> PermissionResult.NoRunner
            }
        }
        val result = run(shell, listOf(capability), on)
        if (result == PermissionResult.Done) {
            store.save(store.consent.value.chose(capability, on).withApplied(capability, on))
            _autoFailed.update { it - capability }
        }
        result
    }

    /**
     * Called when a connection has just become usable: turn on the items the user has not turned off and that are not yet in effect. Nothing is shown; failures are recorded in [autoFailed],
     * and tried again the next time a connection is usable. With no connection it does nothing.
     */
    suspend fun applyPending(): PermissionResult = lock.withLock {
        if (paused()) return@withLock PermissionResult.Failed(PAUSED)
        val shell = runner() ?: return@withLock PermissionResult.NoRunner
        var failure: PermissionResult? = null
        for (c in store.consent.value.pending) {
            val r = run(shell, listOf(c), on = true)
            if (r == PermissionResult.Done) store.save(store.consent.value.withApplied(c, true))
            else if (failure == null) failure = r
            _autoFailed.update { if (r == PermissionResult.Done) it - c else it + c }
        }
        failure ?: PermissionResult.Done
    }

    /** Keeps watching the built-in helper's state: every time it becomes running (the connection has just become usable) it does [applyPending]; during an explicit exit it does not touch system settings. */
    suspend fun applyWhenRunning(status: Flow<BuiltinShellStatus>, active: Flow<Boolean> = flowOf(true)) {
        combine(status, active, ::Pair).collect { (state, allowed) ->
            if (allowed && state == BuiltinShellStatus.Running) applyPending()
        }
    }

    /**
     * Used on unpairing: takes back every item Aira turned on here, plus the authorisation to modify system settings (taken back once regardless of the record; taking back an authorisation that does not exist is harmless).
     * Accessibility or allowlist entries the user turned on in the system are not given here and are not touched. "In effect" is cleared whether it succeeds or not: pairing is gone, so these capabilities no longer take effect;
     * the user's choice stays: on pairing again, the items not turned off are still turned on automatically, and those turned off by hand stay off.
     */
    suspend fun revokeAll(): PermissionResult = lock.withLock {
        val now = store.consent.value
        // The two items share the authorisation to modify system settings, and taking it back once is enough: keep only the RestoreAfterReboot one
        val granted = now.applied.filterNot { it.writesSecureSettings }.toSet() + RecoveryCapability.RestoreAfterReboot
        store.save(now.copy(applied = emptySet()))
        _autoFailed.value = emptySet()
        val shell = runner() ?: return@withLock PermissionResult.NoRunner
        run(shell, granted.toList(), on = false)
    }

    /**
     * Gets Aira's accessibility service running again (used when the service is not running, see [AccessibilityRepair]) without touching any other service:
     * if Aira is not in the list, just add it; if it is there but not bound, first remove it, wait [gapMs] for the system to finish processing, then read the list again and add it back.
     * After removing, it is always added back, even if cancelled midway, so that the service is not left turned off (only when the user paused Aira in this period is it not added back); if adding back fails, the original list is written back and it still reports failure. [RecoveryConsent] is not changed: this is not turning a capability on or taking it back.
     */
    suspend fun restartAccessibility(gapMs: Long): PermissionResult = lock.withLock {
        if (paused()) return@withLock PermissionResult.Failed(PAUSED)
        val shell = runner() ?: return@withLock PermissionResult.NoRunner
        val me = PermissionCommands.accessibilityService(packageName)
        try {
            val current = shell.exec(PermissionCommands.READ_ACCESSIBILITY)
            // Not in the list (the system takes it out when force-stopped): just add it; in the list but not bound: remove then add back, so that the system binds it again
            if (!AccessibilityList.contains(current, me)) return@withLock runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.with(current, me)))
            val removed = runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.without(current, me)))
            if (removed != PermissionResult.Done) return@withLock removed
            withContext(NonCancellable) {
                delay(gapMs)
                // The user paused Aira after removing and before adding back: do not add back, since pausing wants accessibility off anyway
                if (paused()) return@withContext PermissionResult.Failed(PAUSED)
                val now = shell.exec(PermissionCommands.READ_ACCESSIBILITY)
                val back = runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.with(now, me)))
                // When adding back fails, write the original list (with the master switch) back: better to return to "present but not bound" than to let Aira disappear from the list;
                // writing back is only a fallback, and this time it is still reported as adding back failed
                // (what was read carries its newline as it is; it already has Aira, and "with" only tidies it into a clean list, the content unchanged)
                if (back != PermissionResult.Done) runCatching { runAll(shell, PermissionCommands.writeAccessibility(AccessibilityList.with(current, me))) }
                back
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private companion object {
        const val PAUSED = "paused"
    }

    /** Each item runs on its own, and one failing does not block the ones after it; returns the first failure. */
    private suspend fun run(shell: ShellCommandRunner, capabilities: List<RecoveryCapability>, on: Boolean): PermissionResult {
        var failure: PermissionResult? = null
        for (c in capabilities) {
            val r = try {
                runAll(shell, commands(shell, c, on))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
            }
            if (r != PermissionResult.Done && failure == null) failure = r
        }
        return failure ?: PermissionResult.Done
    }

    private suspend fun commands(shell: ShellCommandRunner, c: RecoveryCapability, on: Boolean): List<String> = when (c) {
        RecoveryCapability.RestoreAfterReboot, RecoveryCapability.AutoWirelessDebugging -> when {
            on -> listOf(PermissionCommands.grantWriteSecureSettings(packageName))
            // Another item still needs this authorisation: only record that it is turned off, and do not take it back
            RecoveryCapability.entries.any { it != c && it.writesSecureSettings && store.consent.value.isApplied(it) } -> emptyList()
            else -> listOf(PermissionCommands.revokeWriteSecureSettings(packageName))
        }
        RecoveryCapability.BatteryWhitelist ->
            listOf(if (on) PermissionCommands.whitelistAdd(packageName) else PermissionCommands.whitelistRemove(packageName))
        RecoveryCapability.Accessibility -> {
            val current = shell.exec(PermissionCommands.READ_ACCESSIBILITY)
            val me = PermissionCommands.accessibilityService(packageName)
            PermissionCommands.writeAccessibility(if (on) AccessibilityList.with(current, me) else AccessibilityList.without(current, me))
        }
    }

    private suspend fun runAll(shell: ShellCommandRunner, commands: List<String>): PermissionResult {
        for (cmd in commands) {
            val out = shell.exec(PermissionCommands.checked(cmd))
            if (PermissionCommands.exitCode(out) != 0) return PermissionResult.Failed("$cmd: ${out.trim()}")
        }
        return PermissionResult.Done
    }
}
