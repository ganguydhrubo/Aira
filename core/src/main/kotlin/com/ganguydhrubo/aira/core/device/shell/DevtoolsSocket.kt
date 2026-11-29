package com.ganguydhrubo.aira.core.device.shell

/**
 * The local abstract socket of the WebView debugging interface: one per process with debugging on, named `webview_devtools_remote_<pid>`.
 * When the built-in helper connects on behalf, it accepts only names of this shape, and the pid must belong to Aira's uid.
 */
object DevtoolsSocket {
    private const val PREFIX = "webview_devtools_remote_"
    private val NAME = Regex("""webview_devtools_remote_([1-9][0-9]{0,9})""")

    fun name(pid: Int): String = "$PREFIX$pid"

    /** The pid in the name; null if it is not this shape (extra prefix or suffix, leading 0, out of range). */
    fun pidOf(name: String): Int? = NAME.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

    /** The real uid in `/proc/<pid>/status` (first column of the Uid line); null if there is no such line. */
    fun procUid(status: String): Int? =
        status.lineSequence().firstOrNull { it.startsWith("Uid:") }
            ?.removePrefix("Uid:")?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.toIntOrNull()
}
