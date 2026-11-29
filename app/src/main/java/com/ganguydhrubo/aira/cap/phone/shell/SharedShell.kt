package com.ganguydhrubo.aira.cap.phone.shell

import android.os.Handler
import android.os.Looper

/**
 * One shell connection shared within the process, bound/unbound by reference count; one is built by [com.ganguydhrubo.aira.cap.phone.PhoneServices].
 * Unbinding undoes changes on the shell side such as the virtual display, so tasks and launch recovery must not each bind one and then each unbind it. [create] builds the connection the first time it is needed.
 */
class SharedShell(private val create: () -> ShellBinding) {
    private var connection: ShellBinding? = null
    private var users = 0
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun acquire(): ShellBinding {
        val c = connection ?: create().also { connection = it }
        if (users++ == 0) onMain { c.bind() }
        return c
    }

    @Synchronized
    fun release() {
        check(users > 0) { "release without acquire" }
        if (--users == 0) {
            val c = connection
            onMain { synchronized(this) { if (users == 0) c?.unbind() } }
        }
    }

    /** "Reconnect": when bound but with no helper, asks the watchdog to start one again at once; does nothing when nobody is bound. */
    @Synchronized
    fun reconnect() {
        connection?.takeIf { users > 0 }?.reconnect()
    }

    // Binding/unbinding is all put on the main thread, to avoid interleaving with connection callbacks
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }
}
