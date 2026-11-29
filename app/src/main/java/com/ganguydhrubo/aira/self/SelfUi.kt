package com.ganguydhrubo.aira.self

import com.ganguydhrubo.aira.core.self.SelfScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/** The Workspace file to open: conversation id + sandbox path. */
data class SelfFileRequest(val conversationId: String, val path: String, val name: String?)

/** One self UI request: open a page, or open a file. */
data class SelfUiRequest(
    val id: Long,
    val screen: SelfScreen? = null,
    val file: SelfFileRequest? = null,
    val url: String? = null,
    val loginHost: String? = null,
    val newTab: Boolean = false,
    val show: Boolean = true,
    val note: String? = null,
    val atMs: Long = System.currentTimeMillis(),
)

/**
 * In-process self UI requests. The task runs in the service and the UI in MainActivity; both are in the same process,
 * and a request is kept in a StateFlow, so it can still be handled when the UI comes back. Modelled on [com.ganguydhrubo.aira.memory.MemoryRuntime.openRequest].
 */
class SelfUi {
    private val _request = MutableStateFlow<SelfUiRequest?>(null)
    val request: StateFlow<SelfUiRequest?> = _request.asStateFlow()
    private val serial = AtomicLong()

    fun requestOpen(
        screen: SelfScreen? = null,
        file: SelfFileRequest? = null,
        url: String? = null,
        loginHost: String? = null,
        newTab: Boolean = false,
        show: Boolean = true,
        note: String? = null,
    ): Long {
        val id = serial.incrementAndGet()
        _request.value = SelfUiRequest(id, screen, file, url, loginHost, newTab, show, note)
        return id
    }

    /** The UI has finished handling it; clears only that one, and does not wrongly delete a later request. */
    fun consumed(id: Long) {
        if (_request.value?.id == id) _request.value = null
    }
}

/** The extra brought back when a background notification is tapped. */
internal object SelfIntents {
    const val EXTRA_SCREEN = "aira_self_screen"
    const val EXTRA_FILE = "aira_self_file"
    const val EXTRA_FILE_CONVERSATION = "aira_self_file_conversation"
    const val EXTRA_FILE_NAME = "aira_self_file_name"
    const val EXTRA_URL = "aira_self_url"
    const val EXTRA_LOGIN_HOST = "aira_self_login_host"
    const val EXTRA_NEW_TAB = "aira_self_new_tab"
    const val EXTRA_SHOW = "aira_self_show"
}
