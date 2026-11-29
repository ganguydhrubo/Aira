package com.ganguydhrubo.aira.core.mcp

import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.remote.RemoteTask
import com.ganguydhrubo.aira.core.remote.RemoteTaskPage
import com.ganguydhrubo.aira.core.remote.RemoteTasks
import com.ganguydhrubo.aira.core.remote.StartOutcome

/** A task entry and exit for tests; like the production implementation, the ownership views of HTTP/MCP cannot see each other's tasks. */
class FakeRemoteTasks : RemoteTasks {
    val tasks = LinkedHashMap<String, RemoteTask>()
    val answers = mutableListOf<Pair<String, String>>()
    val cancelled = mutableListOf<String>()
    val steered = mutableListOf<Pair<String, String>>()
    var refuse: String? = null
    private var next = 0

    override fun scope(owner: String): RemoteTasks = object : RemoteTasks {
        override val fileAccess get() = this@FakeRemoteTasks.fileAccess?.scope(owner)
        override fun start(goal: String, conversation: String?, requestId: String?, attachments: List<String>) =
            this@FakeRemoteTasks.start(goal, conversation, requestId, attachments, owner)
        override fun get(id: String) = owned(owner, id)
        override fun list(limit: Int) = owned(owner).take(limit)
        override fun page(limit: Int, before: String?): RemoteTaskPage {
            val rows = owned(owner)
            val from = before?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val page = rows.drop(from).take(limit)
            return RemoteTaskPage(page, if (from + limit < rows.size) (from + limit).toString() else null)
        }
        override fun answer(id: String, text: String) = owned(owner, id) != null && this@FakeRemoteTasks.answer(id, text)
        override fun cancel(id: String) = owned(owner, id) != null && this@FakeRemoteTasks.cancel(id)
        override fun steer(id: String, text: String) = if (owned(owner, id) == null) null else this@FakeRemoteTasks.steer(id, text)
    }

    override fun start(goal: String, conversation: String?, requestId: String?, attachments: List<String>) =
        start(goal, conversation, requestId, attachments, null)

    private fun start(goal: String, conversation: String?, requestId: String?, attachments: List<String>, owner: String?): StartOutcome {
        refuse?.let { return StartOutcome.Refused(it) }
        if (owner != null && conversation != null) {
            tasks.keys.toList().forEach { owned(owner, it) }
            if (tasks.values.any { it.conversation == conversation && it.owner != owner })
                throw com.ganguydhrubo.aira.core.remote.RemoteTaskError.General(
                    com.ganguydhrubo.aira.core.remote.RemoteTaskError.Code.NOT_FOUND, "Conversation not found")
        }
        val n = ++next
        val t = RemoteTask(requestId ?: "t$n", conversation ?: com.ganguydhrubo.aira.core.remote.RemoteTaskService.newConversation(), goal, 1000L * n, null, owner = owner)
        tasks[t.id] = t
        return StartOutcome.Started(t)
    }

    private fun owned(owner: String, id: String): RemoteTask? {
        val task = tasks[id] ?: return null
        if (task.owner == null) tasks[id] = task.copy(owner = owner)
        return tasks[id]?.takeIf { it.owner == owner }
    }

    private fun owned(owner: String): List<RemoteTask> {
        tasks.keys.toList().forEach { owned(owner, it) }
        return tasks.values.filter { it.owner == owner }.reversed()
    }

    override fun get(id: String) = tasks[id]
    override fun list(limit: Int) = tasks.values.reversed().take(limit)

    override fun answer(id: String, text: String): Boolean {
        answers += id to text
        return true
    }

    override fun cancel(id: String): Boolean {
        cancelled += id
        return true
    }

    override fun steer(id: String, text: String): String? {
        val task = tasks[id]?.takeIf { it.state is TaskState.Running } ?: return null
        steered += id to text
        val messageId = "s${steered.size}"
        tasks[id] = task.copy(steers = task.steers + com.ganguydhrubo.aira.core.remote.RemoteSteer(messageId, "received"))
        return messageId
    }

    fun set(id: String, state: TaskState?) {
        tasks[id] = tasks.getValue(id).copy(state = state)
    }
}
