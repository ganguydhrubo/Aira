package com.ganguydhrubo.aira.memory

import android.content.Context
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.learn.memory.MemoryItem
import com.ganguydhrubo.aira.core.learn.memory.MemoryNote
import com.ganguydhrubo.aira.core.learn.memory.MemoryStore
import com.ganguydhrubo.aira.core.learn.memory.ProfileStore
import com.ganguydhrubo.aira.core.learn.memory.TaskMemoryStore
import com.ganguydhrubo.aira.core.learn.skills.SkillNote
import com.ganguydhrubo.aira.settings.KeystoreKeyCipher
import com.ganguydhrubo.aira.settings.MemorySettings
import com.ganguydhrubo.aira.skills.PersonalSkillFiles
import com.ganguydhrubo.aira.knowledge.AppKnowledgeFiles
import com.ganguydhrubo.aira.knowledge.FileScreenMapStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.security.KeyStore
import java.util.UUID

/** The hint under the result card after a run ends; attached by run id to that question-and-answer. */
data class RunNotes(
    val conversationId: String,
    val runId: String,
    val memoryNotes: List<MemoryNote> = emptyList(),
    val usedMemory: List<String> = emptyList(),
    val skillNotes: List<SkillNote> = emptyList(),
)

/** A request to open "Memory and skills" (tapping "Take a look" on the result card): [draftId] is the skill draft to view. */
data class MemoryOpen(val draftId: String? = null)

/**
 * Memory store, personal skills, switches and result-card hints. Built once by the App and handed out through [Owner]: several parallel tasks share the same [MemoryStore],
 * and writes are serialised by its own lock. The first access reads and decrypts from disk, so do not call it on the main thread.
 */
class MemoryRuntime(context: Context) {
    private val app = context.applicationContext

    private var file: EncryptedMemoryFile? = null
    private var store: MemoryStore? = null
    private var skills: PersonalSkillFiles? = null
    private var settings: MemorySettings? = null
    private var profile: ProfileStore? = null
    private var appKnowledge: AppKnowledgeFiles? = null
    private var screenMaps: FileScreenMapStore? = null
    private var taskMemoryFile: TaskMemoryFile? = null
    private var taskMemory: TaskMemoryStore? = null

    /** Learning after a task wraps up runs here: it is not cancelled when the service exits. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _notes = MutableStateFlow<Map<String, RunNotes>>(emptyMap())
    /** Run id -> hint; the UI uses it to show under the result card. */
    val notes: StateFlow<Map<String, RunNotes>> = _notes.asStateFlow()

    private val _open = MutableStateFlow<MemoryOpen?>(null)
    val openRequest: StateFlow<MemoryOpen?> = _open.asStateFlow()

    fun requestOpen(o: MemoryOpen?) { _open.value = o }

    fun publish(n: RunNotes) = _notes.update { it + (n.runId to n) }

    /**
     * Memory entries, for the result card to fetch the hint text on demand. On first access it reads and decrypts from disk in the background, and is empty until read;
     * after that it follows the store.
     */
    fun items(): StateFlow<List<MemoryItem>> {
        val out = MutableStateFlow<List<MemoryItem>>(emptyList())
        scope.launch(Dispatchers.IO) { runCatching { store() }.getOrNull()?.items?.collect { out.value = it } }
        return out.asStateFlow()
    }

    @Synchronized fun file(): EncryptedMemoryFile =
        file ?: EncryptedMemoryFile(app.filesDir, KeystoreKeyCipher(KEY_ALIAS), System::currentTimeMillis).also { file = it }

    @Synchronized fun store(): MemoryStore =
        store ?: MemoryStore(
            file(), System::currentTimeMillis, { UUID.randomUUID().toString() },
            // Read the switch fresh on every save: a change by the user on the page takes effect at once
            inferenceAllowed = { settings().switches.value.inferMemories },
        ).also { store = it }

    @Synchronized fun skills(): PersonalSkillFiles =
        skills ?: PersonalSkillFiles(app.filesDir).also { skills = it }

    @Synchronized fun profile(): ProfileStore =
        profile ?: ProfileStore(FileProfileBackend(File(app.filesDir, "memory/profile.bin"), KeystoreKeyCipher(KEY_ALIAS)), ids = { UUID.randomUUID().toString() }).also { profile = it }

    @Synchronized fun appKnowledge(): AppKnowledgeFiles =
        appKnowledge ?: AppKnowledgeFiles(app.filesDir).also { appKnowledge = it }

    @Synchronized fun screenMaps(): FileScreenMapStore =
        screenMaps ?: FileScreenMapStore(app.filesDir).also { screenMaps = it }

    @Synchronized fun settings(): MemorySettings =
        settings ?: MemorySettings(File(app.filesDir, "memory_settings.json")).also { settings = it }

    @Synchronized fun taskMemoryFile(): TaskMemoryFile =
        taskMemoryFile ?: TaskMemoryFile(app.filesDir, KeystoreKeyCipher(KEY_ALIAS), System::currentTimeMillis).also { taskMemoryFile = it }

    @Synchronized fun taskMemory(): TaskMemoryStore =
        taskMemory ?: TaskMemoryStore(taskMemoryFile(), System::currentTimeMillis, { UUID.randomUUID().toString() }).also { taskMemory = it }

    /** "Clear all": memory, the broken file kept aside, personal skills and drafts are all deleted, and the memory key is recreated; memory hints in the chat are removed too. */
    @Synchronized fun wipeAll() {
        store().clearAll()
        file().wipe()
        taskMemory().clearAll()
        taskMemoryFile().wipe()
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY_ALIAS) }
        File(app.filesDir, "skills").deleteRecursively()
        File(app.filesDir, "knowledge/app-drafts").deleteRecursively()
        File(app.filesDir, "knowledge/apps").deleteRecursively()
        stripMemory(null)
        _notes.update { m -> m.mapValues { (_, n) -> n.copy(skillNotes = emptyList()) } }
    }

    /** These memories were deleted ([ids] null = all): the result cards and chat files no longer mention them. */
    fun stripMemory(ids: Set<String>?) {
        fun keep(id: String) = ids != null && id !in ids
        _notes.update { m -> m.mapValues { (_, n) -> n.copy(memoryNotes = n.memoryNotes.filter { keep(it.memoryId) }, usedMemory = n.usedMemory.filter(::keep)) } }
        runCatching { ConversationStore.shared(app).stripMemory(ids) }
    }

    /** Gives the process's one Application. */
    interface Owner {
        val memory: MemoryRuntime
    }

    companion object {
        const val KEY_ALIAS = "aira-memory"

        fun of(context: Context): MemoryRuntime = (context.applicationContext as? Owner)?.memory
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement MemoryRuntime.Owner to give the memory runtime")
    }
}
