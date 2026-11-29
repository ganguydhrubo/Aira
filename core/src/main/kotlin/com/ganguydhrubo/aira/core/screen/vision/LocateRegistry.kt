package com.ganguydhrubo.aira.core.screen.vision

import java.util.UUID

/** Normalised 0-999 coordinates, the same coordinate system as tap. */
data class Point(val x: Int, val y: Int)

/**
 * Points found by find_visually: registered by (ref, snapshotId), keeping only the latest [capacity] (first in, first out),
 * recording the hash of the screenshot at the time of finding, which tap uses to judge whether the picture changed. The caller does [clear] after any write.
 */
class LocateRegistry(private val capacity: Int = 20) {
    private class Entry(val point: Point, val hash: Long)

    private var next = 1
    private val entries = LinkedHashMap<String, Entry>()

    /** Returns (ref, snapshotId), like ("@v3", "loc_..."). Numbers are not reused within a task. */
    fun put(x: Int, y: Int, hash: Long): Pair<String, String> {
        val ref = "@v${next++}"
        val snapshotId = "loc_${UUID.randomUUID()}"
        entries[key(ref, snapshotId)] = Entry(Point(x, y), hash)
        while (entries.size > capacity) entries.remove(entries.keys.first())
        return ref to snapshotId
    }

    fun get(ref: String, snapshotId: String): Pair<Point, Long>? = entries[key(ref, snapshotId)]?.let { it.point to it.hash }

    fun clear() = entries.clear()

    /** Whether [snapshotId] belongs to a point registered here and still kept. */
    fun has(snapshotId: String): Boolean = entries.keys.any { it.startsWith("$snapshotId|") }

    private fun key(ref: String, snapshotId: String) = "$snapshotId|$ref"
}
