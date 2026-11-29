package com.ganguydhrubo.aira.cap.phone.shell

/**
 * Whether launch_app cold=true can end the process. Ending the process also clears this app's state on any display,
 * so as long as it has a task outside Aira's display (even in the background) it is not ended, and a normal launch is done instead.
 */
enum class ColdStart {
    RESTART, WARM, IN_USE;

    companion object {
        fun decide(taskDisplays: List<Int>, agentDisplay: Int, visibleOnMain: Boolean): ColdStart = when {
            visibleOnMain -> IN_USE
            taskDisplays.any { it != agentDisplay } -> WARM
            else -> RESTART
        }
    }
}
