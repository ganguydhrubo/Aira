package com.ganguydhrubo.aira.core.device.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why it stopped turning on wireless debugging for the user; after stopping, it writes again only after the Wi-Fi changed, the user turned it on by hand, tapped retry, or the helper came up. */
enum class AutoOnBlock {
    /** Wrote on, and the system flipped it back off at once: this Wi-Fi has not been allowed for wireless debugging yet (the system also asks the user whether to allow it). */
    NotAllowedHere,
    /** The system does not allow the write (the write threw or returned failure). */
    Refused,
    /** Turned it on for the user [WirelessDebuggingAutoOn.MAX_WRITES] times in a row and the helper still did not start. */
    GaveUp,
}

/** Whether to turn on wireless debugging for the user right now. */
sealed interface AutoOnGate {
    data object Act : AutoOnGate
    /** Too close to the last write: wait [ms] and come again. */
    data class Wait(val ms: Long) : AutoOnGate
    data class Skip(val reason: AutoOnSkip) : AutoOnGate
}

enum class AutoOnSkip {
    /** The user turned off "turn on wireless debugging automatically" in Aira. */
    Declined,
    /** Aira has no authorisation to modify system settings. */
    NoPermission,
    /** Not on Wi-Fi: the system will not turn on wireless debugging without Wi-Fi (even if written it is flipped back). */
    NoWifi,
    /** Already stopped, see [AutoOnBlock]. */
    Blocked,
}

/**
 * When the built-in helper has to start and wireless debugging is off, turns it on for the user (on only, never off). Once the helper is up it no longer needs wireless debugging,
 * but starting it again (after a phone restart, after an Aira update, when the helper is gone) needs wireless debugging; and stock Android turns it off when Wi-Fi disconnects and after a restart.
 *
 * It writes only when the user has not turned off "turn on wireless debugging automatically", Aira itself holds the authorisation to modify system settings, and Wi-Fi is connected.
 * When the helper has to start it is of course not there, and running a command over the paired connection needs wireless debugging first, so writing directly from the app is the only way; if that cannot be done, it does nothing and the UI still gives the manual way to turn it on.
 *
 * The stock Android behaviour relied on (how AdbDebuggingManager handles `adb_wifi_enabled`):
 * - After the setting is written as 1, the system checks the current Wi-Fi: with no Wi-Fi it writes 0 back at once;
 *   if this network (by BSSID) is not on the "always allow" list, it also writes 0 back at once, and at the same time asks the user "Allow wireless debugging on this network?" (with an "always allow" tick).
 *   If the user taps allow, the system writes 1 again by itself and turns it on; if refused it stays off.
 * - If the network is on the list: it stays 1, and then the wireless debugging service starts (the port is found as usual in the connect step).
 * So after writing, look at [settleMs]: if it reads off in this time, treat it as this Wi-Fi not allowed yet and stop ([AutoOnBlock.NotAllowedHere]),
 * do not write again and again (the system pops up a dialog every time), until the Wi-Fi changes, the user turns it on by hand, taps retry, or the helper comes up ([reset]).
 * Some systems treat this item differently (the write is refused, or has no effect), and it stops the same way, without digging into each vendor's implementation.
 * Writes are spaced by [gapAfter]; after [MAX_WRITES] writes in a row without the helper starting, it also stops.
 */
class WirelessDebuggingAutoOn(
    /** Whether the user wants this item (has not turned off "turn on wireless debugging automatically" in Aira). */
    private val wants: () -> Boolean,
    /** Aira itself holds the authorisation to modify system settings. */
    private val canWrite: () -> Boolean,
    /** The system's wireless debugging switch; null when it cannot be read. */
    private val read: () -> Boolean?,
    /** Writes the wireless debugging switch to on; returns false or throws when the system does not allow it. */
    private val write: () -> Boolean,
    /** Writes the wireless debugging switch to off: if it was turned on for the user when starting the helper and the user then paused Aira, turn it back off. Returns false if it cannot be written. */
    private val writeOff: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
    private val settleMs: Long = SETTLE_MS,
    private val pollMs: Long = POLL_MS,
) {
    private val _blocked = MutableStateFlow<AutoOnBlock?>(null)
    /** The reason it stopped; null when not stopped. Said in one line on the settings page and in the state. */
    val blocked: StateFlow<AutoOnBlock?> = _blocked.asStateFlow()

    /** Writing, waiting for the system to process: changes of the switch in this time are judged here, and others must not follow. */
    @Volatile var writing = false
        private set

    private var writes = 0
    private var lastWriteAt = 0L

    @Synchronized
    fun gate(wifi: Boolean): AutoOnGate {
        if (_blocked.value == null && writes >= MAX_WRITES) _blocked.value = AutoOnBlock.GaveUp
        return decide(wants(), canWrite(), wifi, _blocked.value, writes, now() - lastWriteAt)
    }

    /** Writes on and waits for the system to finish processing. Returns true if the switch stays on; returns false if refused or flipped back, and records the reason and stops. */
    suspend fun turnOn(): Boolean {
        synchronized(this) {
            writing = true
            writes++
            lastWriteAt = now()
        }
        try {
            val accepted = runCatching(write).getOrDefault(false)
            if (!accepted || read() == false) return false.also { block(if (accepted) AutoOnBlock.NotAllowedHere else AutoOnBlock.Refused) }
            var waited = 0L
            while (waited < settleMs) {
                delay(pollMs)
                waited += pollMs
                if (read() == false) return false.also { block(AutoOnBlock.NotAllowedHere) }
            }
            return true
        } finally {
            writing = false
        }
    }

    /** Turns back off the wireless debugging that was turned on for the user (the user paused Aira in the middle of connecting). */
    fun turnOff(): Boolean = canWrite() && runCatching(writeOff).getOrDefault(false)

    /** The Wi-Fi changed, the user turned on wireless debugging by hand or tapped retry, or the helper came up: count from the start. */
    @Synchronized
    fun reset() {
        writes = 0
        lastWriteAt = 0L
        _blocked.value = null
    }

    private fun block(reason: AutoOnBlock) {
        _blocked.value = reason
    }

    companion object {
        /** How long to watch after writing for it being flipped back by the system; the original handles it right after receiving the setting change, and it flips back within a few hundred milliseconds. */
        const val SETTLE_MS = 3_000L
        const val POLL_MS = 250L
        const val MAX_WRITES = 3
        const val BASE_GAP_MS = 10_000L
        const val MAX_GAP_MS = 5 * 60_000L

        /** After [writes] writes, the minimum wait before the next one: no wait the first time, then 10 s, 20 s ... capped at 5 minutes. */
        fun gapAfter(writes: Int): Long =
            if (writes <= 0) 0L else (BASE_GAP_MS shl (writes - 1).coerceAtMost(20)).coerceAtMost(MAX_GAP_MS)

        fun decide(wants: Boolean, canWrite: Boolean, wifi: Boolean, blocked: AutoOnBlock?, writes: Int, sinceLastMs: Long): AutoOnGate {
            if (!wants) return AutoOnGate.Skip(AutoOnSkip.Declined)
            if (!canWrite) return AutoOnGate.Skip(AutoOnSkip.NoPermission)
            if (blocked != null || writes >= MAX_WRITES) return AutoOnGate.Skip(AutoOnSkip.Blocked)
            if (!wifi) return AutoOnGate.Skip(AutoOnSkip.NoWifi)
            val gap = gapAfter(writes)
            return if (sinceLastMs < gap) AutoOnGate.Wait(gap - sinceLastMs) else AutoOnGate.Act
        }
    }
}
