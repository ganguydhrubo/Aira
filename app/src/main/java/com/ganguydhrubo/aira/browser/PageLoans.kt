package com.ganguydhrubo.aira.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lending the page being viewed on the browser page to a task (the user asks Aira on this page): when the user asks, it is first "promised" to that conversation ([offer]);
 * when that conversation's task starts it comes to fetch it ([claim]), and after it is fetched this tab is the task's current web tab, and the task side connects ([bind]).
 * Only one is lent out at a time (there is only one visible page). Life and death still belong to the browser page:
 * - the task ends ([end]): it is returned, and the page stays in front of the user;
 * - the visible tab changes ([swapped], the page opened or closed a popup window): what is lent follows to the visible one;
 * - the user closes the page ([closing]): the page goes to the task to keep using (once taken, the browser page no longer destroys it), and only if it cannot be taken does the browser page close it;
 * - the user touched the page ([touched]): the task is told (and pauses accordingly).
 * For the task side see [Borrower]. [T] is the tab (WebTab in the UI), replaced by something else in tests. Call only on the main thread.
 */
class PageLoans<T : Any> {
    /** What the task side that borrowed the tab has to do. */
    interface Borrower<T : Any> {
        /** Use it as the current tab (borrow it in). Returns false if it cannot be borrowed in. */
        fun take(tab: T): Boolean
        /** Return it (no longer use it). */
        fun giveBack(tab: T)
        /** What is lent was changed to [next]. */
        fun swap(prev: T, next: T)
        /** The user closed the page: take [tab] as its own tab and keep using it; returns false if it cannot be taken. */
        fun adopt(tab: T): Boolean
        /** The user touched this page by hand. */
        fun touched()
    }

    /** One lent out: the task running [runKey] in conversation [conversationId] borrows [tab]; [touches] is how many times the user touched it during the loan. */
    class Loan<T : Any> internal constructor(val conversationId: String, val runKey: String, tab: T) {
        var tab: T = tab
            internal set
        var touches: Int = 0
            internal set
        internal var borrower: Borrower<T>? = null
    }

    private var offered: String? = null
    private var loan: Loan<T>? = null

    private val _lentTo = MutableStateFlow<String?>(null)
    /** The conversation that is borrowing the page right now; null if nothing is lent out. */
    val lentTo: StateFlow<String?> = _lentTo.asStateFlow()

    /** The one lent out right now; null if none. */
    val current: Loan<T>? get() = loan

    /** The user asked on the page, and it is promised to the next task of conversation [conversationId] (replacing an earlier promise). */
    fun offer(conversationId: String) {
        offered = conversationId
    }

    /** The conversation that was promised and has not yet been taken. */
    val offeredTo: String? get() = offered

    /** The page is gone, and a promise made is voided. */
    fun withdraw() {
        offered = null
    }

    /**
     * When the task [runKey] of conversation [conversationId] starts it comes to fetch: it is lent out if it was promised to this conversation, there is a visible page [tab] right now, and it is not lent to anyone else,
     * and the promise is used up with it; otherwise null.
     */
    fun claim(conversationId: String, runKey: String, tab: T?): Loan<T>? {
        if (offered != conversationId || tab == null || loan != null) return null
        offered = null
        return Loan(conversationId, runKey, tab).also {
            loan = it
            _lentTo.value = conversationId
        }
    }

    /**
     * The task side is ready: connect [borrower] and lend the current tab into it. Returns false when what was lent has already been taken back (the page was closed before this) or cannot be lent in,
     * and the lent one that cannot be lent in is voided with it.
     */
    fun bind(l: Loan<T>, borrower: Borrower<T>): Boolean {
        if (loan !== l) return false
        if (!borrower.take(l.tab)) {
            clear()
            return false
        }
        l.borrower = borrower
        return true
    }

    /** Task [runKey] ends: what it borrowed is returned. What was not borrowed by it is left alone. */
    fun end(runKey: String) {
        val l = loan?.takeIf { it.runKey == runKey } ?: return
        clear()
        l.borrower?.giveBack(l.tab)
    }

    /** The visible tab changed from [prev] to [next]: when what was lent is [prev] it follows. */
    fun swapped(prev: T, next: T) {
        val l = loan?.takeIf { it.tab == prev } ?: return
        l.tab = next
        l.borrower?.swap(prev, next)
    }

    /**
     * The browser page is about to close tab [tab]: returns true if the task borrowing it has taken it (the caller no longer destroys it and no longer cares about it), otherwise false.
     * Whether taken or not, this loan ends; any promise made and not yet taken is voided too.
     */
    fun closing(tab: T): Boolean {
        offered = null
        val l = loan?.takeIf { it.tab == tab } ?: return false
        clear()
        val b = l.borrower ?: return false
        if (b.adopt(tab)) return true
        b.giveBack(tab)
        return false
    }

    /** The user touched the visible tab [tab] by hand: the task borrowing it is told. */
    fun touched(tab: T) {
        val l = loan?.takeIf { it.tab == tab } ?: return
        l.touches++
        l.borrower?.touched()
    }

    private fun clear() {
        loan = null
        _lentTo.value = null
    }
}
