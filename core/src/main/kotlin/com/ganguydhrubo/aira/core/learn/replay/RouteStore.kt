package com.ganguydhrubo.aira.core.learn.replay

/** The routes that have been learned. */
interface RouteStore {
    fun all(): List<Route>
    fun put(r: Route)
    fun remove(id: String)
    fun clear()
    fun count(): Int

    /** Reads the one with [id], rewrites it and writes it back; [change] returning null changes nothing. An implementation used concurrently must lock as a whole, so no other change can slip in between the read and the write. */
    fun update(id: String, change: (Route) -> Route?) {
        all().firstOrNull { it.id == id }?.let(change)?.let(::put)
    }

    /** When there is already a route for the same template, replaces the old one with the new one (see [replacing]). An implementation used concurrently must lock as a whole. */
    fun putReplacing(r: Route) {
        val old = all().filter { it.template == r.template }
        put(replacing(r, old))
        old.filter { it.id != r.id }.forEach { remove(it.id) }
    }
}

/** The same route: each step's tool, arguments and target are identical (anchors differ slightly on every screen read, so they do not count). */
fun samePath(a: Route, b: Route): Boolean =
    a.steps.size == b.steps.size && a.steps.zip(b.steps).all { (x, y) -> x.tool == y.tool && x.argsJson == y.argsJson && x.target == y.target }

/**
 * What the new route carries when it replaces an old route of the same template: the success count takes the maximum; if the path did not change, the failure count and disabled state are kept
 * (where the same route mismatched before should not be wiped by a new recording); if the path changed it is a new way of doing it, and the failure count starts from zero.
 */
fun replacing(r: Route, old: List<Route>): Route {
    val successes = maxOf(r.successes, old.maxOfOrNull { it.successes } ?: 0)
    val same = old.firstOrNull { samePath(it, r) } ?: return r.copy(successes = successes)
    return r.copy(successes = successes, consecutiveMisses = same.consecutiveMisses, missStep = same.missStep, disabled = same.disabled)
}
