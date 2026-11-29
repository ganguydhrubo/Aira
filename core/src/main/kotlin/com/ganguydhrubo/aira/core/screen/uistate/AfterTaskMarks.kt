package com.ganguydhrubo.aira.core.screen.uistate

/**
 * What the model decided for an app in this task "to do when the task ends": keep it (keep) or close it (close), with a one-line reason.
 * Unmarked ones follow the default: stay in the background, and one that is playing sound is closed at the end (done by the phone side when the task ends). Marking the same app again, the last one counts.
 * [userId] null is the original copy; for the other copy (clone, work profile) it is that user's id.
 */
class AfterTaskMarks {
    data class Mark(val packageName: String, val userId: Int?, val keep: Boolean, val reason: String) {
        /** The key agreed with the phone side: the original copy is the package name, the other copy is package@user. */
        val key: String get() = key(packageName, userId)
    }

    private val marks = LinkedHashMap<String, Mark>()

    /** Record one; returns the previous one for this app (null if none). */
    @Synchronized
    fun mark(packageName: String, userId: Int?, keep: Boolean, reason: String): Mark? {
        val m = Mark(packageName, userId, keep, reason)
        return marks.remove(m.key).also { marks[m.key] = m }
    }

    @Synchronized
    fun all(): List<Mark> = marks.values.toList()

    fun keepKeys(): List<String> = all().filter { it.keep }.map { it.key }
    fun closeKeys(): List<String> = all().filter { !it.keep }.map { it.key }

    companion object {
        fun key(packageName: String, userId: Int?): String = if (userId == null) packageName else "$packageName@$userId"
    }
}
