package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.device.access.AppAccessState
import com.ganguydhrubo.aira.core.proactive.NoticeDecision
import com.ganguydhrubo.aira.core.proactive.NoticeFilter
import com.ganguydhrubo.aira.core.proactive.NoticeInbox
import com.ganguydhrubo.aira.core.proactive.NoticeRecord

/**
 * State of the "App access" setting right now: [known] says whether it could be read; when it could, [blocked] holds the disabled package names.
 * Not being able to read it is not the same as nothing being disabled: then we do not know which apps are off limits, so the proactive feature stays fully stopped (no reading, no sending, nothing brought into tasks); what was already collected stays untouched.
 */
data class AppGate(val known: Boolean, val blocked: Set<String>) {
    companion object {
        /** From what "App access" has stored: carries whether it could be read along (carrying only the disabled list would treat "unreadable" as "nothing disabled"). */
        fun of(state: AppAccessState) = AppGate(state.available, state.blocked)
    }
}

/** How apps disabled in "App access" look to the proactive feature: no digesting; once disabled, what was already received is removed too. All called on the serial coroutine of ProactiveRuntime. */
internal object BlockedApps {
    /** Whether this app's notifications may be read now (the package-name gate, before reading content): when "App access" is unreadable, none are read. */
    fun readable(pkg: String, allowed: Set<String>, gate: AppGate): Boolean =
        gate.known && NoticeFilter.decidePackage(pkg, allowed, gate.blocked) == NoticeDecision.Keep

    /** Whether this notification is accepted now (checked again after cleaning and splitting): when "App access" is unreadable, none are accepted. */
    fun admits(r: NoticeRecord, allowed: Set<String>, gate: AppGate): Boolean =
        gate.known && NoticeFilter.decide(r, allowed, gate.blocked) == NoticeDecision.Keep

    /**
     * Whether this app may be digested now: ticked, not set to "do not learn from it", not disabled in "App access", not Aira itself.
     * An unreadable "App access" is not handled here ([blocked] is empty then): the digest side uses this to clear pending events, and when it is unreadable it should only stay paused, not clear.
     */
    fun learnEligible(pkg: String, allowed: Set<String>, optOut: Set<String>, blocked: Set<String>): Boolean =
        pkg in allowed && pkg !in optOut && pkg !in blocked && !NoticeFilter.isSelf(pkg)

    /**
     * The disabled apps changed ([blocked] is the whole current set): their records are removed from the inbox (verdicts and reminders follow the inbox),
     * in-flight triage requests for them are cancelled, pending events are dropped and in-flight digest requests cancelled (the digest side uses [learnEligible]),
     * and their stored raw notifications and derived sentences are removed too.
     */
    fun purge(blocked: Set<String>, inbox: NoticeInbox, triage: TriageRunner, learn: LearnRunner) {
        inbox.removePackages { it !in blocked }
        triage.dropApps { it !in blocked }
        learn.forgetApps(blocked)
    }

    /**
     * "App access" changed ([gate] is the current one): if readable, purge according to the disabled set ([purge]); if unreadable, delete nothing (we do not know which are disabled).
     * In both cases triage and digest look again: when unreadable they stop in-flight requests and wait; once readable they continue. Purge first, then look, so disabled apps are never sent out again.
     */
    fun accessChanged(gate: AppGate, inbox: NoticeInbox, triage: TriageRunner, learn: LearnRunner) {
        if (gate.known) purge(gate.blocked, inbox, triage, learn) else learn.poke()
        triage.poke()
    }
}
