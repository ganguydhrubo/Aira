package com.ganguydhrubo.aira.core.cap.sandbox

/**
 * The result of one sandbox command. [output] is the merged standard output and standard error (at most 1 MB),
 * more is dropped and counted in [droppedBytes]; [killedBySystem]: killed by the system (mostly out of memory); [network]: whether it was online while running.
 */
data class CommandResult(
    val exitCode: Int, val timedOut: Boolean, val killedBySystem: Boolean, val durationMs: Long,
    val output: String, val droppedBytes: Long, val network: Boolean,
)
