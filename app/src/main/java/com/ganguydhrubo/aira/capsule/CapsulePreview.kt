package com.ganguydhrubo.aira.capsule

import android.graphics.Bitmap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow

/** Maximum number of small pictures per second on the card. */
const val PREVIEW_FPS = 5

/**
 * Frames to push for the card's small picture: at most one per [intervalMs], keeping only the newest of those arriving in between; a frame identical to the last pushed one ([same]) is not pushed.
 * Collected only while the card is expanded, cancelled when collapsed, and nothing is pushed when not collected.
 */
fun <T : Any> Flow<T>.previewFrames(intervalMs: Long = 1_000L / PREVIEW_FPS, same: (T, T) -> Boolean = { a, b -> a === b }): Flow<T> = flow {
    var last: T? = null
    conflate().collect { f ->
        val prev = last
        if (prev != null && (prev === f || same(prev, f))) return@collect
        last = f
        emit(f)
        delay(intervalMs)
    }
}

/**
 * A new frame identical to the previous one (the same image, or the same size with identical pixels) is not pushed: the web view hands over a fresh copy every time.
 * Old frames on the virtual display get recycled, so check [Bitmap.isRecycled] first and never compare pixels of a recycled image.
 */
fun sameFrame(a: Bitmap, b: Bitmap): Boolean =
    a === b || !a.isRecycled && !b.isRecycled && a.width == b.width && a.height == b.height && a.sameAs(b)
