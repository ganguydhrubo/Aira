package com.ganguydhrubo.aira.cap.phone.shell

import kotlinx.coroutines.flow.StateFlow
import com.ganguydhrubo.aira.shell.IAiraShell

/** A connection to the shell-identity service; [SharedShell] binds/unbinds by reference count, and callers look only at these items. */
interface ShellBinding {
    /** The service's interface when connected during binding, otherwise null. */
    val shell: StateFlow<IAiraShell?>

    /** Was connected, is still needed, but is disconnected now. Reset after reconnecting or unbinding. */
    val dropped: StateFlow<Boolean>

    fun bind()

    /** After unbinding no virtual display, mute or clipboard changes are left behind. */
    fun unbind()

    /** "Reconnect": a manual retry when it could not connect back automatically after disconnecting. */
    fun reconnect()
}
