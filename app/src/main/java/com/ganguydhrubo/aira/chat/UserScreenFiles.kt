package com.ganguydhrubo.aira.chat

import android.content.Context
import com.ganguydhrubo.aira.cap.sandbox.SandboxDirs
import com.ganguydhrubo.aira.cap.sandbox.WorkspaceKey
import com.ganguydhrubo.aira.core.screen.user.CapturedScreen
import com.ganguydhrubo.aira.core.screen.user.UserScreen
import com.ganguydhrubo.aira.core.screen.user.UserScreenJson
import com.ganguydhrubo.aira.core.screen.user.UserScreenSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Screens sent by the user are stored with the conversation: in that conversation's workspace (`/workspace/screens/<number>.jpg` and `.json`), in the same place as attachments,
 * and they disappear together when the conversation's workspace is deleted; commands in the sandbox can also read the image. Reads and writes both go through the workspace file gate (a command in the sandbox that swaps in a link cannot read or write elsewhere),
 * and writes hold the tree-lock permit (mutually exclusive with reset).
 */
class UserScreenFiles(
    private val dirs: SandboxDirs,
    private val resolveWorkspace: (String) -> WorkspaceKey = WorkspaceKey::Conversation,
) {
    constructor(context: Context) : this(SandboxDirs(context), WorkspaceResolver.resolver(context))

    /** Stores into conversation [conversationId] and returns a description with the number. */
    suspend fun save(conversationId: String, shot: CapturedScreen): UserScreen = dirs.tree.shared {
        withContext(Dispatchers.IO) {
            val id = "s" + UUID.randomUUID().toString().replace("-", "").take(12)
            val screen = shot.screen.copy(id = id)
            val ws = dirs.workspace(resolveWorkspace(conversationId))
            ws.mkdirs()
            shot.jpeg?.let { dirs.gate.replace(ws, "$DIR/$id.jpg", it) }
            dirs.gate.replace(ws, "$DIR/$id.json", UserScreenJson.encode(screen).toByteArray())
            screen
        }
    }

    suspend fun screen(conversationId: String, id: String): UserScreen? = read(conversationId, "$id.json")?.let { UserScreenJson.decode(String(it)) }

    suspend fun image(conversationId: String, id: String): ByteArray? = read(conversationId, "$id.jpg")

    /** The screens in this conversation, handed to a task to fetch by number. */
    fun source(conversationId: String): UserScreenSource = object : UserScreenSource {
        override suspend fun screen(id: String) = this@UserScreenFiles.screen(conversationId, id)
        override suspend fun image(id: String) = this@UserScreenFiles.image(conversationId, id)
    }

    private suspend fun read(conversationId: String, name: String): ByteArray? = withContext(Dispatchers.IO) {
        if (!SAFE.matches(name)) return@withContext null
        runCatching {
            dirs.gate.openRead(dirs.workspace(resolveWorkspace(conversationId)), "$DIR/$name").use { f ->
                if (f.size > MAX_BYTES) null else f.read(0, f.size.toInt())
            }
        }.getOrNull()
    }

    private companion object {
        const val DIR = "screens"
        const val MAX_BYTES = 20L shl 20
        val SAFE = Regex("^[A-Za-z0-9_-]{1,64}\\.(jpg|json)$")
    }
}
