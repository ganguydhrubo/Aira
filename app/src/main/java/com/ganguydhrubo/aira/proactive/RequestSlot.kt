package com.ganguydhrubo.aira.proactive

/**
 * The "request slot" shared by triage and digest: the proactive feature's background requests go one at a time.
 *
 * If each side managed its own in-flight request, when both happen to be due they would each send one at once: one more connection used, and each would also check the budget separately. So whoever wants to send first looks at whether this slot
 * is held by the other side, and waits if so; when the other side finishes (or is cancelled) it tells the waiting one to look again ([wakeOthers]) -- nothing else would.
 * No preemption: one already sending finishes. Who goes after a request finishes: triage first (reminders are visible to the user) -- after triage finishes it first looks at whether it has anything left
 * to send, then calls digest; after digest finishes it first calls triage, then looks at itself. When the slot is free and both come due at the same moment, whoever looks first sends first, with no separate order.
 *
 * Not thread safe: all used on the serial coroutine of ProactiveRuntime. When used alone (tests, or only one side turned on) each side has its own slot, unrelated to the other.
 */
internal class RequestSlot {
    private var holder: Any? = null
    private val wakers = LinkedHashMap<Any, () -> Unit>()

    /** The slot is held by someone else. */
    fun heldByOther(who: Any): Boolean = holder != null && holder !== who

    fun take(who: Any) {
        check(!heldByOther(who)) { "another background request is in flight" }
        holder = who
    }

    /** Release (does nothing if not held by oneself). */
    fun release(who: Any) {
        if (holder === who) holder = null
    }

    /** [wake]: after someone else releases the slot, tell [who] to look again. */
    fun listen(who: Any, wake: () -> Unit) {
        wakers[who] = wake
    }

    fun unlisten(who: Any) {
        wakers.remove(who)
    }

    /** Tell everyone waiting other than [who] to look again. */
    fun wakeOthers(who: Any) {
        wakers.filterKeys { it !== who }.values.toList().forEach { it() }
    }
}
