package com.ganguydhrubo.aira.core.agent

/** The explicit all-off value of the speed switches; the App's first-run defaults are decided by FeatureFlags. */
data class SpeedFlags(
    val inlineScreen: Boolean = false,
    val batchSteps: Boolean = false,
    val replay: Boolean = false,
    val deepLinks: Boolean = false,
    val lightSteps: Boolean = false,
    val parallelTasks: Boolean = false,
    /** When compacting, the summary is written as four structured sections and the estimate is calibrated with real usage (this changes what the model sees; to be decided after an evaluation comparison). */
    val structuredCompaction: Boolean = false,
    /** Elements first: the main model gets a picture only when the screen cannot be read clearly or the model asks for one. */
    val adaptiveVision: Boolean = false,
    val tablesAtBirth: Boolean = false,
) {
    private fun on(): Map<String, Boolean> = mapOf(
        "inlineScreen" to inlineScreen, "batchSteps" to batchSteps,
        "replay" to replay, "deepLinks" to deepLinks, "lightSteps" to lightSteps, "parallelTasks" to parallelTasks,
        "structuredCompaction" to structuredCompaction,
        "adaptiveVision" to adaptiveVision, "tablesAtBirth" to tablesAtBirth,
    )

    /** The names of the switches that are on, joined by commas in alphabetical order; "none" when all are off. [parse] can read it back. */
    fun describe(): String = on().filterValues { it }.keys.sorted().joinToString(",").ifEmpty { NONE }

    companion object {
        private const val NONE = "none"
        val OFF = SpeedFlags()
        private val KEYS = OFF.on().keys
        /** Switches that were promoted or removed: saved settings and evaluation parameters may still have them, and on reading they are skipped. */
        private val RETIRED = setOf("cacheFriendlyPrune")

        /** "none" (or empty) = all off; otherwise comma-separated `key=on|off`, or just the key name (= on). An unknown key or value throws [IllegalArgumentException]. */
        fun parse(spec: String): SpeedFlags {
            val s = spec.trim()
            if (s.isEmpty() || s == NONE) return OFF
            val set = mutableMapOf<String, Boolean>()
            for (item in s.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                val key = item.substringBefore('=').trim()
                val value = if ('=' in item) item.substringAfter('=').trim() else "on"
                if (key in RETIRED) continue
                require(key in KEYS) { "unknown speed flag: $key" }
                set[key] = when (value) {
                    "on" -> true
                    "off" -> false
                    else -> throw IllegalArgumentException("speed flag $key must be on or off, got $value")
                }
            }
            fun f(k: String) = set[k] ?: false
            return SpeedFlags(f("inlineScreen"), f("batchSteps"), f("replay"), f("deepLinks"), f("lightSteps"), f("parallelTasks"), f("structuredCompaction"), f("adaptiveVision"), f("tablesAtBirth"))
        }
    }
}
