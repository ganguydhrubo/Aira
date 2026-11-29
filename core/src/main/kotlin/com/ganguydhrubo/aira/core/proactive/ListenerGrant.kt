package com.ganguydhrubo.aira.core.proactive

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Result of "authorise via the Aira helper". The UI gives only one sentence per category and does not show the raw command output. */
sealed interface GrantResult {
    data object Granted : GrantResult
    /** Neither the helper nor a paired connection can be used (the command did not run at all). */
    data object HelperUnavailable : GrantResult
    /** The command ran, but the system still has no access; [output] is the shortened command output, for the log only. */
    data class Refused(val output: String) : GrantResult
    /** The command did not finish in the time limit. */
    data object TimedOut : GrantResult
}

/**
 * Turns on "notification access" for Aira's notification listener as the shell user: runs once only after the user taps the button and confirms, never automatically in the background.
 * Pure logic: running the command and waiting for the system to take effect are passed in as parameters, so it can be tested with fakes.
 */
object ListenerGrant {
    const val EXEC_TIMEOUT_MS = 10_000L
    const val WAIT_MS = 2_000L
    const val POLL_MS = 200L
    const val OUTPUT_LOG_LIMIT = 120

    /**
     * Builds the grant command. The package name and class name are first validated whole against a strict character set (only ASCII letters, digits, `_`, `.`, and `$` for the class name),
     * and a failure throws [IllegalArgumentException]; an unvalidated string is never put into a shell command.
     * The component name is then wrapped in single quotes: a `$` in the class name is not expanded as a variable by sh (validation guarantees there is no single quote inside).
     */
    fun command(packageName: String, className: String): String {
        require(validPackage(packageName)) { "bad package name" }
        require(validClass(className)) { "bad class name" }
        return "cmd notification allow_listener '$packageName/$className'"
    }

    fun validPackage(s: String): Boolean = valid(s, allowDollar = false)
    fun validClass(s: String): Boolean = valid(s, allowDollar = true)

    // Judged character by character, no regex: not affected by regex dialects of different platforms (e.g. whether \w accepts non-ASCII letters, whether $ can match before a trailing line break)
    private fun valid(s: String, allowDollar: Boolean): Boolean {
        if (s.isEmpty() || s.length > 255) return false
        if (s.first() == '.' || s.last() == '.') return false
        return s.all { c ->
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '.' || (allowDollar && c == '$')
        }
    }

    /**
     * The whole authorisation: if access is already there it counts as success at once; otherwise first make sure the listener component is enabled (a grant on a disabled component is taken back by the system),
     * run the command within [EXEC_TIMEOUT_MS], then within [WAIT_MS] check every [POLL_MS] whether the system has taken effect; once it has, call [onGranted].
     * An exception from [exec] (other than the caller itself being cancelled) is treated as the helper being unusable.
     */
    suspend fun run(
        command: String,
        exec: suspend (String) -> String,
        authorized: () -> Boolean,
        ensureEnabled: () -> Unit,
        onGranted: () -> Unit,
    ): GrantResult {
        if (authorized()) {
            onGranted()
            return GrantResult.Granted
        }
        ensureEnabled()
        val output = try {
            withTimeoutOrNull(EXEC_TIMEOUT_MS) { exec(command) } ?: return GrantResult.TimedOut
        } catch (e: CancellationException) {
            // Only rethrown when the caller itself is cancelled; a timeout inside the command channel and the like (also a CancellationException) counts as the helper being unusable
            currentCoroutineContext().ensureActive()
            return GrantResult.HelperUnavailable
        } catch (e: Exception) {
            return GrantResult.HelperUnavailable
        }
        var waited = 0L
        while (true) {
            if (authorized()) {
                onGranted()
                return GrantResult.Granted
            }
            if (waited >= WAIT_MS) break
            delay(POLL_MS)
            waited += POLL_MS
        }
        return GrantResult.Refused(shorten(output))
    }

    /** Keeps the command output to one line, shortened, for the log. */
    fun shorten(output: String): String {
        val one = output.trim().replace(Regex("\\s+"), " ")
        return if (one.length <= OUTPUT_LOG_LIMIT) one else one.take(OUTPUT_LOG_LIMIT) + "…"
    }
}
