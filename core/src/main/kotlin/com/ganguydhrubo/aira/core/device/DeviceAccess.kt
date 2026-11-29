package com.ganguydhrubo.aira.core.device

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Main screen state, unrelated to the Agent's virtual display. When the state cannot be read the port reports an error, and it does not presume unlocked. */
data class DeviceState(val interactive: Boolean, val keyguardShowing: Boolean, val deviceLocked: Boolean,
    val secure: Boolean, val helperAvailable: Boolean, val userUnlocked: Boolean) {
    val ready: Boolean get() = interactive && !keyguardShowing && !deviceLocked && userUnlocked
}

enum class CredentialKind { Pin, Password }

/** Credentials exist only briefly in the deterministic flow on this device; no toString that carries the original text is provided. Erased after use. */
class DeviceCredential(val kind: CredentialKind, val value: CharArray, val revision: String = "") : AutoCloseable {
    override fun close() { value.fill('\u0000') }
    override fun toString() = "DeviceCredential($kind, redacted)"

    companion object {
        fun valid(kind: CredentialKind, value: CharArray): Boolean = when (kind) {
            CredentialKind.Pin -> value.size in 4..16 && value.all { it in '0'..'9' }
            CredentialKind.Password -> value.size in 4..64 && value.all { it in ' '..'~' }
        }
    }
}

/** Platform adapter: wake, show the system credential page, confirm the input target, input. It never changes the system lock-screen credentials. */
interface DeviceAccessPort {
    suspend fun state(): DeviceState
    suspend fun wake(): Boolean
    suspend fun dismiss(): Boolean
    /** When the secure lock screen is still on the notification / fingerprint page, tries one generic system navigation to reveal the credential page; it does not recognise text and does not enter credentials. */
    suspend fun revealCredential(): Boolean = false
    /** If after swiping up it is still the biometric-first page with no credential field, does one generic fallback tap (taps the largest tappable target); does nothing if no target is found. */
    suspend fun revealCredentialFallback(): Boolean = false
    suspend fun credentialReady(kind: CredentialKind): Boolean
    /** Read-only recognition of the one current system credential field; returns null when unknown, ambiguous or unsupported by the platform, and does not focus or type. */
    suspend fun detectedCredentialKind(): CredentialKind? = null
    /** When the credential page cannot be recognised, gives a restricted diagnosis without on-screen text or credentials, to help locate gaps in the generic recognition rules. */
    suspend fun credentialDiagnostics(): List<String> = emptyList()
    suspend fun enter(credential: DeviceCredential): Boolean
}

/** The permission and credentials come from the phone's settings and cannot be changed from the computer. A placeholder is persisted before input, and after failure / cancel / crash there is no automatic retry. */
interface DeviceAccessStore {
    val enabled: Boolean
    /** The independent switch for tasks on this device, not tied to [enabled]; off by default. */
    val localEnabled: Boolean get() = false
    val credentialConfigured: Boolean
    val attemptBlocked: Boolean
    fun credential(): DeviceCredential?
    fun beginAttempt(credential: DeviceCredential): Boolean
    /** Before this device's task enters credentials, it records its own placeholder; returns false when the switch is off or paused. */
    fun beginLocalAttempt(): Boolean = false
    fun completeAttempt(credential: DeviceCredential)
}

data class DeviceAccessResult(val status: String, val state: DeviceState?, val enabled: Boolean,
    val credentialConfigured: Boolean, val attemptBlocked: Boolean,
    val storedKind: CredentialKind? = null, val detectedKind: CredentialKind? = null,
    val keyguardDiagnostics: List<String> = emptyList(),
    /** This flow really took the phone from screen-off / locked to usable (wake, swipe up or injecting the credential); unlocking by the user midway does not count. */
    val performedUnlock: Boolean = false)

/** One copy shared by the whole process. Concurrent calls are serialised, and success depends on the system state, not on the return code of a key or command. */
class DeviceAccess(private val port: DeviceAccessPort, private val store: DeviceAccessStore,
    private val pollMs: Long = 150, private val waitMs: Long = 5_000) {
    private val mutex = Mutex()

    suspend fun state(): DeviceAccessResult {
        val s = read()
        return result(if (s == null) "device_unavailable" else "state", s)
    }

    suspend fun wake(): DeviceAccessResult = mutex.withLock {
        prepare(local = false) { true }?.let { return@withLock it }
        val before = read() ?: return@withLock result("device_unavailable")
        if (before.interactive) return@withLock result("awake", before)
        if (!port.wake()) return@withLock result("wake_failed", read())
        val after = await { it.interactive }
        result(if (after?.interactive == true) "awake" else "wake_failed", after)
    }

    /** Unlock from a remote source (connected computer): only the remote switch counts. */
    suspend fun unlock(authorized: () -> Boolean = { true }): DeviceAccessResult = unlockUsing(local = false, authorized)

    /** Unlock for tasks on this device (started from the UI or scheduled): only this device's switch counts, independent of the remote switch. */
    suspend fun unlockLocal(authorized: () -> Boolean = { true }): DeviceAccessResult = unlockUsing(local = true, authorized)

    /** The source authorisation can only narrow the corresponding switch further; it is checked again after waiting for the lock and the system UI, and before every operation. */
    private suspend fun unlockUsing(local: Boolean, authorized: () -> Boolean): DeviceAccessResult = mutex.withLock {
        fun allowed() = (if (local) store.localEnabled else store.enabled) && authorized()
        prepare(local, authorized)?.let { return@withLock it }
        var now = read() ?: return@withLock result("device_unavailable")
        if (now.ready) return@withLock result("unlocked", now)
        var woke = false
        if (!now.interactive) {
            if (!allowed()) return@withLock result("disabled", now)
            if (!port.wake()) return@withLock result("wake_failed", read())
            woke = true
            now = await { !allowed() || it.interactive } ?: return@withLock result("device_unavailable")
            if (!allowed()) return@withLock result("disabled", now)
            if (!now.interactive) return@withLock result("wake_failed", now)
        }
        if (!allowed()) return@withLock result("disabled", now)
        val wasSecure = now.secure
        // When this flow has just woken the screen, the lock screen may not be ready to accept dismiss: retry within the same bounded wait ([waitMs]), re-checking authorisation each time
        if (!retrying(enabled = woke, ::allowed) { port.dismiss() }) {
            return@withLock result(if (allowed()) "dismiss_failed" else "disabled", read())
        }
        now = await { !allowed() || it.ready || it.secure && it.keyguardShowing } ?: return@withLock result("device_unavailable")
        if (!allowed()) return@withLock result("disabled", now)
        // A non-secure lock screen swiped open by this flow, or a screen-off woken by this flow: counts as unlocked by this flow; a secure lock screen that opened without credentials being entered was unlocked by the user at the same time
        if (now.ready) return@withLock result("unlocked", now, performedUnlock = woke || !wasSecure)
        if (!now.secure) return@withLock result("unlock_failed", now)
        // The remote branch looks at the placeholder before loading the credential, saving one decryption; this device's own placeholder is checked atomically by beginLocalAttempt before input
        if (!local && store.attemptBlocked) return@withLock result("attempt_blocked", now)
        val credential = store.credential() ?: return@withLock result("credential_required", now)
        credential.use {
            if (!DeviceCredential.valid(it.kind, it.value)) return@withLock result("credential_unavailable", now)
            var targetReady = false
            var revealed = false
            var fallbackTried = false
            var waited = 0L
            while (!targetReady && waited < waitMs) {
                val current = read() ?: return@withLock result("device_unavailable")
                if (current.ready) return@withLock result("unlocked", current)
                if (!allowed()) return@withLock result("disabled", current)
                if (!current.helperAvailable) return@withLock result("helper_unavailable", current)
                targetReady = port.credentialReady(it.kind)
                // After dismiss, give the system credential page one polling period first; only if it is still not recognised do one navigation, to avoid a needless swipe on a PIN page that is already usable.
                if (!targetReady) {
                    if (!revealed && waited >= pollMs) {
                        if (!allowed()) return@withLock result("disabled", current)
                        revealed = true
                        port.revealCredential()
                    } else if (revealed && !fallbackTried && waited >= pollMs * 2) {
                        // When after swiping up it is still the biometric-first page (no credential field), give one more chance of a fallback tap.
                        if (!allowed()) return@withLock result("disabled", current)
                        fallbackTried = true
                        port.revealCredentialFallback()
                    }
                    delay(pollMs); waited += pollMs
                }
            }
            if (!targetReady) {
                val current = read() ?: return@withLock result("device_unavailable")
                if (current.ready) return@withLock result("unlocked", current)
                if (!allowed()) return@withLock result("disabled", current)
                if (!current.helperAvailable) return@withLock result("helper_unavailable", current)
                val detected = port.detectedCredentialKind()
                val diagnostics = port.credentialDiagnostics()
                if (detected != null && detected != it.kind) {
                    return@withLock result("credential_kind_mismatch", current, it.kind, detected, diagnostics)
                }
                return@withLock result("unsupported_keyguard", current, keyguardDiagnostics = diagnostics)
            }
            if (!allowed()) return@withLock result("disabled", read())
            val reserved = if (local) store.beginLocalAttempt() else store.beginAttempt(it)
            if (!reserved) return@withLock result("attempt_blocked", read())
            // From now on the placeholder is kept even if interrupted, so it is not entered again. It is cleared only when the system is unlocked.
            if (!allowed()) return@withLock result("disabled", read())
            if (!port.enter(it)) {
                val after = read()
                if (after?.ready == true) { store.completeAttempt(it); return@withLock result("unlocked", after) }
                return@withLock result("input_failed", after)
            }
            now = await { s -> s.ready } ?: return@withLock result("device_unavailable")
            if (now.ready) { store.completeAttempt(it); result("unlocked", now, performedUnlock = true) }
            else result("unlock_failed", now)
        }
    }

    private suspend fun prepare(local: Boolean, authorized: () -> Boolean): DeviceAccessResult? {
        val on = if (local) store.localEnabled else store.enabled
        if (!on || !authorized()) return result("disabled", read())
        val s = read() ?: return result("device_unavailable")
        if (!s.userUnlocked) return result("first_unlock_required", s)
        if (!s.helperAvailable) return result("helper_unavailable", s)
        return null
    }

    private suspend fun read(): DeviceState? = try { port.state() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
    private suspend fun await(done: (DeviceState) -> Boolean): DeviceState? {
        var waited = 0L
        var s = read()
        while (s != null && !done(s) && waited < waitMs) { delay(pollMs); waited += pollMs; s = read() }
        return s
    }
    /** Returns true if [action] succeeds; when [enabled] and it fails, tries again after [pollMs], for no more than [waitMs] in total, and stops as soon as [allowed] is taken back. */
    private suspend fun retrying(enabled: Boolean, allowed: () -> Boolean, action: suspend () -> Boolean): Boolean {
        var waited = 0L
        while (true) {
            if (action()) return true
            if (!enabled || waited >= waitMs || !allowed()) return false
            delay(pollMs); waited += pollMs
        }
    }
    private fun result(status: String, s: DeviceState? = null, storedKind: CredentialKind? = null, detectedKind: CredentialKind? = null,
        keyguardDiagnostics: List<String> = emptyList(), performedUnlock: Boolean = false) =
        DeviceAccessResult(status, s, store.enabled, store.credentialConfigured, store.attemptBlocked, storedKind, detectedKind,
            keyguardDiagnostics, performedUnlock)
}
