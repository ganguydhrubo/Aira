package com.ganguydhrubo.aira.cap.phone.shell

import com.ganguydhrubo.aira.core.device.shell.HelperLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import com.ganguydhrubo.aira.shell.IAiraShell

/**
 * The connection to the built-in helper. The helper process is resident and does not end when unbound: on unbinding it is asked to undo this time's changes ([IAiraShell.releaseAll]),
 * with the same effect as the service ending; on binding again the Binder in hand is used directly. When there is no helper the watchdog is asked to start one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BuiltinShellConnection(hub: HelperHub, need: () -> Unit) : ShellBinding {
    // Single thread: undo and the next publish run in order; undo is a synchronous binder call and is not put on the main thread
    private val link = HelperLink(
        hub.shell,
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1)),
        release = { it.releaseAll() },
        need = need,
    )

    override val shell: StateFlow<IAiraShell?> get() = link.shell
    override val dropped: StateFlow<Boolean> get() = link.dropped
    override fun bind() = link.bind()
    override fun unbind() = link.unbind()
    override fun reconnect() = link.reconnect()
}
