package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.run.Attendance
import com.ganguydhrubo.aira.core.run.ChannelPeer
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.run.RunProvenance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream

/** Where a queued item came from: the user explicitly chose "queue", or the steer missed the end of the current task and can only be queued for the next one. */
enum class QueuedSource { Explicit, Fallback }

/**
 * Messages in this conversation waiting for the next task to start: ones the user chose to queue, or steers that did not get handed to the current task in time.
 * [claimed] exists only in memory: the service has taken it and is registering the run; if the process is killed now, it is still pending after restart (better to run it twice than lose it).
 */
data class QueuedFollowUp(
    val id: String,
    val conversationId: String,
    val text: String,
    val createdAt: Long = 0L,
    val source: QueuedSource = QueuedSource.Explicit,
    val claimed: Boolean = false,
    /** Queueing must not change the task's identity; after recovery it still runs in the original channel, replies there, and applies the matching unlock policy. */
    val provenance: RunProvenance = RunProvenance(),
    val channelPeer: ChannelPeer? = null,
    val channelMessageId: String? = null,
)

/** How queue items are saved to disk; tests swap in an in-memory implementation. */
interface FollowUpQueueStore {
    fun load(): List<QueuedFollowUp>
    fun save(items: List<QueuedFollowUp>)
}

/** A queue that exists only in memory, used by tests and as the default dependency of `FollowUpQueue`. */
class MemoryFollowUpQueueStore(initial: List<QueuedFollowUp> = emptyList()) : FollowUpQueueStore {
    private var items = initial.toList()
    @Synchronized override fun load(): List<QueuedFollowUp> = items
    @Synchronized override fun save(items: List<QueuedFollowUp>) { this.items = items.toList() }
}

/**
 * Queue ledger in the app's private directory: each add or remove writes a temporary file, syncs to disk, then replaces atomically.
 * If it cannot be read, move the original file to `.corrupt-timestamp` and keep it, treat the queue as empty, and do not overwrite a file the user may still want to look at.
 * `claimed` is not saved to disk: if the process is killed after taking an item and before the run is registered, the item is still pending after restart.
 */
class FileFollowUpQueueStore(private val file: File) : FollowUpQueueStore {
    @Synchronized override fun load(): List<QueuedFollowUp> {
        if (!file.isFile) return emptyList()
        return runCatching {
            Json.parseToJsonElement(file.readText()).jsonArray.mapNotNull { element ->
                val o = element as? JsonObject ?: return@mapNotNull null
                val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val conversationId = o["conversationId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val text = o["text"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                QueuedFollowUp(
                    id = id,
                    conversationId = conversationId,
                    text = text,
                    createdAt = o["createdAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                    source = QueuedSource.entries.firstOrNull { it.name == o["source"]?.jsonPrimitive?.contentOrNull }
                        ?: QueuedSource.Explicit,
                    provenance = provenance(o),
                    channelPeer = channelPeer(o),
                    channelMessageId = o["channelMessageId"]?.jsonPrimitive?.contentOrNull,
                )
            }.distinctBy { it.id }
        }.getOrElse {
            // Keep the bad file so the next write does not overwrite it; add a serial number if it repeats within the same millisecond
            var backup = File(file.parentFile, file.name + ".corrupt-" + System.currentTimeMillis())
            var n = 1
            while (backup.exists()) backup = File(file.parentFile, file.name + ".corrupt-" + System.currentTimeMillis() + "-" + n++)
            runCatching { file.renameTo(backup) }
            emptyList()
        }
    }

    @Synchronized override fun save(items: List<QueuedFollowUp>) {
        file.parentFile?.mkdirs()
        val json = JsonArray(items.map { q ->
            buildJsonObject {
                put("id", q.id)
                put("conversationId", q.conversationId)
                put("text", q.text)
                put("createdAt", q.createdAt)
                put("source", q.source.name)
                put("provenance", buildJsonObject {
                    put("origin", q.provenance.origin.name)
                    put("attendance", q.provenance.attendance.name)
                })
                q.channelPeer?.let { peer -> put("channelPeer", buildJsonObject {
                    put("channelId", peer.channelId)
                    put("peerId", peer.peerId)
                    put("threadId", peer.threadId)
                }) }
                put("channelMessageId", q.channelMessageId)
            }
        }).toString()
        val temp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temp).use { out -> out.write(json.toByteArray(Charsets.UTF_8)); out.fd.sync() }
        if (!temp.renameTo(file)) {
            temp.delete()
            error("follow-up queue rename failed")
        }
    }

    private fun provenance(o: JsonObject): RunProvenance {
        val value = o["provenance"] as? JsonObject ?: return RunProvenance()
        return RunProvenance(
            origin = RunOrigin.entries.firstOrNull { it.name == value["origin"]?.jsonPrimitive?.contentOrNull }
                ?: RunOrigin.Ui,
            attendance = Attendance.entries.firstOrNull { it.name == value["attendance"]?.jsonPrimitive?.contentOrNull }
                ?: Attendance.Present,
        )
    }

    private fun channelPeer(o: JsonObject): ChannelPeer? {
        val peer = o["channelPeer"] as? JsonObject ?: return null
        return runCatching {
            ChannelPeer(
                peer.getValue("channelId").jsonPrimitive.content,
                peer.getValue("peerId").jsonPrimitive.content,
                peer.getValue("threadId").jsonPrimitive.content,
            )
        }.getOrNull()
    }
}

/**
 * Persistent FIFO of the next task in the same conversation: both what the user explicitly queued and the steer fallback are here.
 * The service takes only one per conversation at a time ([claimNext]); after taking it, it registers the run, and [remove]s it when execution really starts.
 * `changes` is the only source the UI sees (including items already claimed but not yet removed; the UI hides them by `claimed`).
 */
class FollowUpQueue(private val store: FollowUpQueueStore = MemoryFollowUpQueueStore()) {
    private val _changes = MutableStateFlow(store.load())
    val changes: StateFlow<List<QueuedFollowUp>> = _changes.asStateFlow()

    /** Idempotent by id: when the same message is queued again, it is replaced by a new unclaimed version (used when sending races with task end). */
    @Synchronized
    fun add(item: QueuedFollowUp): Boolean {
        val current = _changes.value
        val next = if (current.any { it.id == item.id }) {
            current.map { if (it.id == item.id) item.copy(claimed = false) else it }
        } else current + item.copy(claimed = false)
        return publish(next)
    }

    /** User cancel: an item already claimed (starting) cannot be cancelled. */
    @Synchronized
    fun cancel(id: String): QueuedFollowUp? {
        val item = _changes.value.firstOrNull { it.id == id && !it.claimed } ?: return null
        return if (publish(_changes.value.filterNot { it.id == id })) item else null
    }

    /**
     * Take the next one: only items whose conversation is idle and which are not yet claimed; when [onlyConversation] is given, look only at that conversation.
     * With no conversation given, take at most one per conversation (in queue order). Claim is not saved to disk: dying before registration retries, and after registration the followUpId in the run record removes duplicates.
     */
    @Synchronized
    fun claimNext(isFree: (String) -> Boolean, onlyConversation: String? = null,
        alreadyStarted: (QueuedFollowUp) -> Boolean = { false }): List<QueuedFollowUp> {
        val picked = mutableListOf<QueuedFollowUp>()
        val conversations = mutableSetOf<String>()
        for (item in _changes.value) {
            if (item.claimed || alreadyStarted(item)) continue
            if (onlyConversation != null && item.conversationId != onlyConversation) continue
            if (!conversations.add(item.conversationId)) continue
            if (!isFree(item.conversationId)) { conversations.remove(item.conversationId); continue }
            picked += item
            if (onlyConversation != null) break
        }
        if (picked.isEmpty()) return emptyList()
        val ids = picked.map { it.id }.toSet()
        _changes.value = _changes.value.map { if (it.id in ids) it.copy(claimed = true) else it }
        return picked
    }

    /** The run started executing, a registered run needs recovery de-duplication, or a capacity-queued item was cancelled: remove this item from the ledger and save to disk. */
    @Synchronized
    fun remove(id: String): Boolean {
        val current = _changes.value
        if (current.none { it.id == id }) return false
        return publish(current.filterNot { it.id == id })
    }

    /** The user paused Aira: the whole queue is cleared and saved to disk, so nothing starts by itself after resume. Returns the items removed. */
    @Synchronized
    fun clear(): List<QueuedFollowUp> {
        val current = _changes.value
        if (current.isEmpty() || !publish(emptyList())) return emptyList()
        return current
    }

    @Synchronized
    fun dropConversation(conversationId: String) {
        val current = _changes.value
        if (current.none { it.conversationId == conversationId }) return
        publish(current.filterNot { it.conversationId == conversationId })
    }

    /** Queued items of this conversation not yet taken, in order. */
    @Synchronized
    fun pendingFor(conversationId: String): List<QueuedFollowUp> =
        _changes.value.filter { it.conversationId == conversationId && !it.claimed }

    @Synchronized
    fun containsId(id: String): Boolean = _changes.value.any { it.id == id }

    @Synchronized
    fun contains(conversationId: String): Boolean =
        _changes.value.any { it.conversationId == conversationId && !it.claimed }

    /** Save to disk first, then publish the in-memory state; if the disk write fails, the caller must not report this item as persistently queued. */
    private fun publish(items: List<QueuedFollowUp>): Boolean {
        val next = items.toList()
        return runCatching {
            store.save(next)
            _changes.value = next
        }.isSuccess
    }
}
