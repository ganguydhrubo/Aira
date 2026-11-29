package com.ganguydhrubo.aira.browser

/**
 * Where the browser page's web view is attached. There is only one web tab (kept in the process), but there may be several browser pages at once: when the App's UI has more than one instance
 * (one more is opened from a notification, the desktop or another App, covering the original), every instance may be sitting on the browser page, and each leaves a container for the web page.
 * A view can be attached to only one container at a time, and if attached wrongly (to the covered one) what the user sees is a blank screen.
 *
 * Rule: attach to the one, among those with a container, that most recently came to the foreground ([started]); among equally new ones take the later. When that one leaves, switch to the most recent among the rest.
 * [close] tells the caller whether the one leaving was the last: only when the last one leaves (and it is not a rotation) is the web page closed, and another place leaving the browser page does not close the web page someone else is looking at.
 *
 * [C] is the container that carries the view, and [A] is the UI this place is in (when attached, the view's context is switched to it). Call only on the main thread.
 */
class PageHosts<C : Any, A : Any> {
    /** One browser page. */
    class Host<C : Any, A : Any>(val activity: A) {
        /** The container this place keeps for the web page right now; null when no web page is open. */
        var container: C? = null
            internal set
        internal var startedAt = 0L
    }

    private val hosts = mutableListOf<Host<C, A>>()
    private var clock = 0L

    /** This place entered the browser page. */
    fun open(host: Host<C, A>) {
        if (host !in hosts) hosts += host
    }

    /** This place left the browser page (or the UI is gone); returns true when no other browser page remains. */
    fun close(host: Host<C, A>): Boolean {
        hosts.remove(host)
        host.container = null
        return hosts.isEmpty()
    }

    /** This place came back to the foreground (became visible). */
    fun started(host: Host<C, A>) {
        host.startedAt = ++clock
    }

    /** This place's container appeared or disappeared. */
    fun setContainer(host: Host<C, A>, container: C?) {
        host.container = container
    }

    /** The place the view should be attached to: among those still on the browser page and having a container, the one most recently in the foreground; null if none. */
    fun target(): Host<C, A>? =
        hosts.withIndex().filter { it.value.container != null }
            .maxWithOrNull(compareBy<IndexedValue<Host<C, A>>>({ it.value.startedAt }, { it.index }))?.value
}
