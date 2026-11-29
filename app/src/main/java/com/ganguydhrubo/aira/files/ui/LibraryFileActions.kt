package com.ganguydhrubo.aira.files.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.sandbox.SandboxDirs
import com.ganguydhrubo.aira.chat.AttachFilesProvider
import com.ganguydhrubo.aira.chat.SharedFile
import com.ganguydhrubo.aira.chat.SharedDraftCopy
import com.ganguydhrubo.aira.chat.WorkspaceResolver
import com.ganguydhrubo.aira.core.cap.sandbox.ShareRules
import com.ganguydhrubo.aira.ui.viewer.FileViewer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import com.ganguydhrubo.aira.chat.ui.AttachFiles
import com.ganguydhrubo.aira.chat.ui.ChatViewModel
import com.ganguydhrubo.aira.chat.ui.PendingAttachment
import com.ganguydhrubo.aira.settings.ui.models.use
import com.ganguydhrubo.aira.voice.ui.nameOf

/** The source of the file library; a workspace path must be a path under /workspace/. */
sealed interface LibraryFileHandle {
    data class Workspace(val conversationId: String, val path: String) : LibraryFileHandle
    data class Exported(val file: SharedFile) : LibraryFileHandle
}

enum class LibraryAttachmentResult { Added, Full, Unavailable, Failed }

/** The plan before a batch is added; [accepted] has duplicate sources removed and is cut to the remaining slots of the target draft. */
data class LibraryAddPlan(
    val accepted: List<LibraryFileHandle>,
    val duplicates: Int,
    val overLimit: Int,
)

/** One item that has been copied and is waiting to be merged; [release] frees the copy if it is not taken. */
data class LibraryStaged(
    val attachment: PendingAttachment,
    val source: LibraryFileHandle,
    val release: () -> Unit,
)

/** The result of merging a batch of files into the draft; [unavailable] means the target draft cannot take the whole batch. */
data class LibraryMergeResult(
    val added: Int,
    val duplicates: Int,
    val full: Int,
    val unavailable: Boolean = false,
)

/** The final result of a batch add from the file library, for the UI to summarise in a notice. */
data class LibraryBatchOutcome(
    val added: Int,
    val duplicates: Int,
    val overLimit: Int,
    val failed: List<String>,
    val unavailable: Boolean = false,
) {
    val accepted: Int get() = added + duplicates
}

/** The result of multi-select sharing from the file library; [shared] is the number of files handed to the system share sheet. */
data class LibraryShareOutcome(val shared: Int, val failed: List<String>)

/** File library operations. Workspace files are copied through the gate; exported file preview and sharing use the original MediaStore URI. */
object LibraryFileActions {
    private val startupLock = Any()
    private var orphanCleanupDone = false

    /** An ordinary attachment draft is not restored across processes; before this process first creates a copy, the copies left by the last process are cleaned up. */
    private fun cleanupOrphanedDraftCopies(context: Context) = synchronized(startupLock) {
        if (!orphanCleanupDone) {
            File(context.filesDir, "library-attachments").listFiles()?.forEach { it.deleteRecursively() }
            orphanCleanupDone = true
        }
    }

    /** An immediate check, which only means it was readable at the time of the check; later operations still reopen the source. */
    suspend fun isAvailable(context: Context, source: LibraryFileHandle): Boolean = withContext(Dispatchers.IO) {
        try {
            when (source) {
                is LibraryFileHandle.Workspace -> {
                    require(source.conversationId.isNotBlank())
                    val rel = requireNotNull(AttachFiles.relative(source.path))
                    val dirs = SandboxDirs(context)
                    dirs.gate.openRead(dirs.workspace(WorkspaceResolver.resolveFor(context, source.conversationId)), rel).use { it.input().read() }
                }
                is LibraryFileHandle.Exported -> {
                    val uri = Uri.parse(source.file.uri)
                    require(uri.scheme == "content" && uri.authority == "media")
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { it.read() }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun preview(context: Context, source: LibraryFileHandle): Boolean =
        show(context, source) { uri, name -> FileViewer.open(context, uri, name) }

    suspend fun share(context: Context, source: LibraryFileHandle): Boolean =
        show(context, source) { uri, name -> FileViewer.share(context, uri, name) }

    /**
     * Multi-select sharing: workspace files are first copied to the cache and turned into FileProvider URIs, and exported files use the original URI directly.
     * When some files fail to prepare the rest are still shared, and the failed ones are left for the UI to summarise.
     */
    suspend fun shareAll(
        context: Context,
        sources: List<LibraryFileHandle>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): LibraryShareOutcome {
        val caller = currentCoroutineContext()
        val staged = mutableListOf<File>()
        var opened = false
        return withContext(NonCancellable) {
            try {
                val uris = ArrayList<Uri>(sources.size)
                val failed = mutableListOf<String>()
                withContext(Dispatchers.Main.immediate) { onProgress(0, sources.size) }
                sources.forEachIndexed { index, source ->
                    caller.ensureActive()
                    val uri = prepareShare(context, source, staged)
                    if (uri == null) failed += nameOf(source) else uris += uri
                    withContext(Dispatchers.Main.immediate) { onProgress(index + 1, sources.size) }
                }
                if (uris.isEmpty()) return@withContext LibraryShareOutcome(0, failed)
                val started = withContext(Dispatchers.Main.immediate) {
                    caller.ensureActive()
                    startShare(context, uris)
                }
                if (!started) {
                    staged.forEach { runCatching { it.parentFile?.deleteRecursively() } }
                    return@withContext LibraryShareOutcome(0, sources.map(::nameOf))
                }
                opened = true
                LibraryShareOutcome(uris.size, failed)
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!opened) staged.forEach { runCatching { it.parentFile?.deleteRecursively() } }
                throw e
            } catch (_: Exception) {
                if (!opened) staged.forEach { runCatching { it.parentFile?.deleteRecursively() } }
                LibraryShareOutcome(0, sources.map(::nameOf))
            }
        }
    }

    private suspend fun prepareShare(
        context: Context,
        source: LibraryFileHandle,
        staged: MutableList<File>,
    ): Uri? = when (source) {
        is LibraryFileHandle.Exported ->
            if (isAvailable(context, source)) Uri.parse(source.file.uri) else null
        is LibraryFileHandle.Workspace -> {
            val copy = stage(context, source, forDraft = false) ?: return null
            staged += copy.file
            Uri.parse(copy.attachment.uri)
        }
    }

    private fun startShare(context: Context, uris: List<Uri>): Boolean = try {
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }.setType(shareMime(uris.map { runCatching { context.contentResolver.getType(it) }.getOrNull() }))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // ClipData lets the grant cover all URIs; some receivers also rely on it to get the file name and type.
        val clip = runCatching { ClipData.newUri(context.contentResolver, "", uris.first()) }
            .getOrElse { ClipData.newRawUri("", uris.first()) }
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        send.clipData = clip
        context.startActivity(
            Intent.createChooser(send, context.getString(R.string.file_library_share))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (_: Exception) {
        false
    }

    /** First copy the sources, then merge into the target draft on the main thread; switching conversations during the copy does not change the target. */
    suspend fun addToDraft(context: Context, viewModel: ChatViewModel, targetConversationId: String,
                           source: LibraryFileHandle): LibraryAttachmentResult {
        val caller = currentCoroutineContext()
        return withContext(NonCancellable) {
            val copy = stage(context, source, forDraft = true) ?: return@withContext LibraryAttachmentResult.Failed
            var accepted = false
            try {
                val result = withContext(Dispatchers.Main.immediate) {
                    caller.ensureActive()
                    viewModel.addLibraryAttachment(targetConversationId, copy.attachment, source) { copy.file.parentFile?.deleteRecursively() }
                }
                accepted = result == LibraryAttachmentResult.Added
                result
            } finally {
                if (!accepted) copy.file.parentFile?.deleteRecursively()
            }
        }
    }

    /**
     * Batch add: first plan against the target draft, then copy one by one, and merge once at the end.
     * When cancelled during copying, it stops once the current file is copied, and all copies not yet merged are released.
     */
    suspend fun addAllToDraft(
        context: Context,
        viewModel: ChatViewModel,
        targetConversationId: String,
        sources: List<LibraryFileHandle>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): LibraryBatchOutcome {
        val caller = currentCoroutineContext()
        return withContext(NonCancellable) {
            val plan = withContext(Dispatchers.Main.immediate) {
                caller.ensureActive()
                viewModel.planLibraryAttachments(targetConversationId, sources)
            } ?: return@withContext LibraryBatchOutcome(0, 0, 0, emptyList(), unavailable = true)
            val staged = mutableListOf<LibraryStaged>()
            val failed = mutableListOf<String>()
            // Once the merge call returns, the copies belong to ChatViewModel; on cancellation or an exception only those not yet merged are released.
            var committed = false
            try {
                withContext(Dispatchers.Main.immediate) { onProgress(0, plan.accepted.size) }
                plan.accepted.forEachIndexed { index, source ->
                    caller.ensureActive()
                    val copy = stage(context, source, forDraft = true)
                    if (copy == null) failed += nameOf(source)
                    else staged += LibraryStaged(copy.attachment, source) { copy.file.parentFile?.deleteRecursively() }
                    withContext(Dispatchers.Main.immediate) { onProgress(index + 1, plan.accepted.size) }
                }
                val merged = withContext(Dispatchers.Main.immediate) {
                    caller.ensureActive()
                    viewModel.addLibraryAttachments(targetConversationId, staged, plan.overLimit).also { committed = true }
                }
                LibraryBatchOutcome(
                    added = merged.added,
                    duplicates = plan.duplicates + merged.duplicates,
                    overLimit = plan.overLimit + merged.full,
                    failed = failed,
                    unavailable = merged.unavailable,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!committed) staged.forEach { runCatching { it.release() } }
                throw e
            } catch (_: Exception) {
                if (!committed) staged.forEach { runCatching { it.release() } }
                LibraryBatchOutcome(0, plan.duplicates, plan.overLimit, failed, unavailable = false)
            }
        }
    }

    private fun nameOf(source: LibraryFileHandle): String = when (source) {
        is LibraryFileHandle.Workspace -> source.path.substringAfterLast('/')
        is LibraryFileHandle.Exported -> source.file.name
    }

    private suspend fun show(context: Context, source: LibraryFileHandle, open: (Uri, String) -> Unit): Boolean {
        if (source is LibraryFileHandle.Exported) {
            if (!isAvailable(context, source)) return false
            return try {
                withContext(Dispatchers.Main.immediate) {
                    open(Uri.parse(source.file.uri), source.file.name)
                }
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        val caller = currentCoroutineContext()
        return withContext(NonCancellable) {
            val copy = stage(context, source, forDraft = false) ?: return@withContext false
            var opened = false
            try {
                withContext(Dispatchers.Main.immediate) {
                    caller.ensureActive()
                    open(Uri.parse(copy.attachment.uri), copy.attachment.name)
                }
                opened = true
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            } finally {
                if (!opened) copy.file.parentFile?.deleteRecursively()
            }
        }
    }

    /**
     * The file name of the copy: path separators and control characters are replaced with `_`, and it is cut short by UTF-8 bytes (the file name limit is 255 bytes, and `.tmp` is added when copying),
     * keeping the extension and not splitting a character (when put into a draft or previewed, the type is recognised by extension), and it is the same function that export and import of attachments use.
     */
    internal fun copyName(raw: String): String =
        ShareRules.fitName(raw.replace(Regex("[\\\\/\\u0000-\\u001f]"), "_"))
            .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "attachment"

    private data class Copy(val file: File, val attachment: PendingAttachment)

    private suspend fun stage(context: Context, source: LibraryFileHandle, forDraft: Boolean): Copy? =
        withContext(Dispatchers.IO + NonCancellable) {
            cleanupOrphanedDraftCopies(context)
            val name = copyName(when (source) {
                is LibraryFileHandle.Workspace -> source.path.substringAfterLast('/')
                is LibraryFileHandle.Exported -> source.file.name
            })
            val root = if (forDraft) File(context.filesDir, "library-attachments") else File(context.cacheDir, "library-viewing")
            if (!forDraft) {
                val cutoff = System.currentTimeMillis() - 24 * 60 * 60_000L
                root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
            }
            val dir = File(root, UUID.randomUUID().toString())
            try {
                check(dir.mkdirs())
                val file = File(dir, name)
                val tmp = File(dir, "$name.tmp")
                when (source) {
                    is LibraryFileHandle.Workspace -> {
                        require(source.conversationId.isNotBlank())
                        val rel = requireNotNull(AttachFiles.relative(source.path))
                        val dirs = SandboxDirs(context)
                        dirs.gate.openRead(dirs.workspace(WorkspaceResolver.resolveFor(context, source.conversationId)), rel).use { gated ->
                            SharedDraftCopy.copy(gated.input(), tmp, file) { dir.usableSpace }
                        }
                    }
                    is LibraryFileHandle.Exported -> {
                        val uri = Uri.parse(source.file.uri)
                        require(uri.scheme == "content" && uri.authority == "media")
                        requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                            SharedDraftCopy.copy(input, tmp, file) { dir.usableSpace }
                        }
                    }
                }
                dir.setLastModified(System.currentTimeMillis())
                val uri = FileProvider.getUriForFile(context, AttachFilesProvider.authority(context.packageName), file)
                Copy(file, PendingAttachment(uri.toString(), name, file.length()))
            } catch (_: Exception) {
                dir.deleteRecursively()
                null
            }
        }
}

/** The MIME used when sharing: image/* if all are images, the specific type if all are the same type, and */* if mixed or unknown. */
internal fun shareMime(types: List<String?>): String {
    if (types.isEmpty() || types.any { it.isNullOrBlank() }) return "*/*"
    val known = types.filterNotNull()
    return when {
        known.size == 1 -> known.first()
        known.all { it.startsWith("image/") } -> "image/*"
        known.distinct().size == 1 -> known.first()
        else -> "*/*"
    }
}
