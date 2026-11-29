package com.ganguydhrubo.aira.core.screen.visual

import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.tool.RECALL_KEEP
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.refExpired
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The latest [RECALL_KEEP] screen reads, for look-back by view_past_screens; protected pages and payment pages keep no picture. */
internal class Recall(val id: Int, val step: Int, val app: String?, val png: ByteArray?, val elementsText: String)

/**
 * Picture numbering and look-back shared by several screens: screenshotId counts up uniformly within a task, and view_past_screens can find it whichever screen it belongs to.
 * [step] is the round the current call is in (the "step N" of the loop), the step in the look-back record.
 */
internal class Shots {
    var step = 0
    var lastId = 0
        private set
    val recalls = ArrayDeque<Recall>()

    fun next(): Int = ++lastId

    fun remember(r: Recall) {
        recalls.addLast(r)
        while (recalls.size > RECALL_KEEP) recalls.removeFirst()
    }

    /**
     * The screenshotId of a picture taken as a snapshotId (common when operating while looking at the picture): the picture number is only for look-back and cannot be used to tap.
     * A screen-read number is never purely digits; a purely numeric one that does not exceed the picture numbers already issued is this kind of mistake, and it is pointed out honestly which to use.
     */
    fun idAsSnapshot(o: JsonObject): ToolExecution? {
        val p = o["snapshotId"] as? JsonPrimitive ?: return null
        val n = p.content.trim().toIntOrNull() ?: return null
        if (n < 1 || n > lastId) return null
        return refExpired(Feedback.format("screenshot_id_as_snapshot", "id" to n), "screenshot_id")
    }
}
