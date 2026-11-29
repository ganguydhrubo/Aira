package com.ganguydhrubo.aira.core.run.record

/** Receiver of run records. The implementer swallows disk write errors itself: a failed record must not affect the task. */
interface RunSink {
    fun event(e: RunEvent)

    /** [png] is the [mediaId]-th saved frame. */
    fun media(mediaId: Int, png: ByteArray) {}

    companion object {
        val NONE: RunSink = object : RunSink {
            override fun event(e: RunEvent) {}
        }
    }
}
