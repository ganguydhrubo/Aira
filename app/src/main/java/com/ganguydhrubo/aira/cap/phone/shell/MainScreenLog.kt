package com.ganguydhrubo.aira.cap.phone.shell

/**
 * The record of tasks that "came to the top" of the main screen (display 0), fed once by the built-in helper each time it looks at the task list ([scan]).
 * It records facts only, and does not judge whether an agent action caused them (that is on the Aira side, see MainScreenSpill):
 * one entry when the top task of the main screen changes; one entry too when it is still that task but its top page changed ([Arrival.sameTask]).
 * Each entry carries which display this task was on when last seen ([Arrival.from], [NEW] if never seen before), by which ones moved over from another display (handover) are recognised.
 * Pure logic, the clock is given by the caller.
 */
internal class MainScreenLog(private val keepMs: Long = KEEP_MS) {
    /** A task seen: [topActivity] is the full class name of its top page, [standard] is an ordinary app page (not home, recents, assistant and the like). */
    data class Task(
        val taskId: Int,
        val displayId: Int,
        val packageName: String?,
        val userId: Int,
        val topActivity: String?,
        val standard: Boolean = true,
    )

    data class Arrival(
        val taskId: Int,
        val packageName: String?,
        val userId: Int,
        val at: Long,
        val from: Int,
        val sameTask: Boolean,
        val standard: Boolean,
        val topActivity: String? = null,
    )

    private var top: Task? = null
    private var displays: Map<Int, Int> = emptyMap()
    private val arrivals = ArrayDeque<Arrival>()

    /**
     * Feeds the task list once ([tasks]: tasks on all displays, ordered by recent use, in the same order as the system getTasks).
     * When [record] is false it only records how things look now as a baseline and does not record what popped up (changed during the time it was not watching, and it cannot be told when).
     */
    fun scan(tasks: List<Task>, now: Long, record: Boolean) {
        val mainTop = tasks.firstOrNull { it.displayId == MAIN }
        val last = top
        if (record && mainTop != null && last != null) {
            when {
                mainTop.taskId != last.taskId -> add(mainTop, now, displays[mainTop.taskId] ?: NEW, sameTask = false)
                mainTop.topActivity != last.topActivity -> add(mainTop, now, MAIN, sameTask = true)
            }
        }
        top = mainTop
        displays = tasks.associate { it.taskId to it.displayId }
        while (arrivals.isNotEmpty() && now - arrivals.first().at > keepMs) arrivals.removeFirst()
    }

    private fun add(t: Task, now: Long, from: Int, sameTask: Boolean) {
        arrivals.addLast(Arrival(t.taskId, t.packageName, t.userId, now, from, sameTask, t.standard, t.topActivity))
    }

    /** The top task of the main screen now; -1 if not yet seen or the main screen has no task. */
    val topTaskId: Int get() = top?.taskId ?: -1

    /** Records from [since] (inclusive) onward, in order. */
    fun since(since: Long): List<Arrival> = arrivals.filter { it.at >= since }

    /** Which display this task was last seen on; -1 if it is gone. */
    fun displayOf(taskId: Int): Int = displays[taskId] ?: -1

    companion object {
        const val MAIN = 0
        const val NEW = -1
        const val KEEP_MS = 60_000L
    }
}
