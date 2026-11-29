package com.ganguydhrubo.aira.cap.phone.display

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A virtual display built only when used: built by [get] when a task first opens an app, or first uses a system command or event tool, and after that it is always the same one; a pure conversation task never builds it.
 * [width] and [height] are the size of the display to be built, and before it is built screen reading reports the size with them.
 * The generic is only so that unit tests can swap in a fake; in the product it is [LazyAgentDisplay].
 */
class LazyDisplay<T : Any>(width: Int, height: Int, private val sizeOf: ((T) -> Pair<Int, Int>)? = null, private val create: suspend () -> T) {
    private val initialWidth = width
    private val initialHeight = height
    val width: Int get() = made?.let { sizeOf?.invoke(it)?.first } ?: initialWidth
    val height: Int get() = made?.let { sizeOf?.invoke(it)?.second } ?: initialHeight
    private val lock = Mutex()
    @Volatile private var made: T? = null

    /** The display already built; null if not yet built. It never builds one. */
    val current: T? get() = made

    /** Gets the display, building it on the first call; if building fails it throws, and the next call tries again. */
    suspend fun get(): T = made ?: lock.withLock { made ?: create().also { made = it } }
}

typealias LazyAgentDisplay = LazyDisplay<AgentDisplay>
