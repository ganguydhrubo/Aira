package com.ganguydhrubo.aira.voice.ui

import android.content.Context
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.about.DownloadPhase
import com.ganguydhrubo.aira.about.UpdateMirrorStore
import com.ganguydhrubo.aira.download.DownloadProgress
import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment
import com.ganguydhrubo.aira.voice.model.VoiceModelRef
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceCatalog
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceLanguage
import com.ganguydhrubo.aira.voice.ondevice.VoicePackCatalog
import com.ganguydhrubo.aira.voice.ondevice.VoicePackEntry
import com.ganguydhrubo.aira.voice.ondevice.VoicePackInstaller
import com.ganguydhrubo.aira.voice.ondevice.VoicePackInstaller.ImportInput
import com.ganguydhrubo.aira.voice.ondevice.VoicePackInstaller.ImportResult
import com.ganguydhrubo.aira.voice.ondevice.VoicePackInstaller.Preflight
import com.ganguydhrubo.aira.voice.ondevice.VoicePackStatus
import com.ganguydhrubo.aira.voice.ondevice.VoicePackStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One voice pack card. [progress] exists only while downloading or when the last download failed (and is not yet installed); [importing] means importing from a file is in progress.
 */
data class VoicePackCard(
    val entry: VoicePackEntry,
    val status: VoicePackStatus,
    val progress: DownloadProgress?,
    val recommended: Boolean,
    val importing: Boolean = false,
)

/** Something that needs the user's confirmation before downloading. */
sealed interface VoicePackPrompt {
    /** A metered network: the size is stated, and the user confirms before downloading. */
    data class Metered(val entry: VoicePackEntry, val bytes: Long) : VoicePackPrompt
}

/** A line of result hint above the cards (the latest one). */
sealed interface VoicePackNotice {
    data class NoSpace(val needed: Long, val free: Long) : VoicePackNotice
    data object Unsupported : VoicePackNotice
    /** A download or import is already in progress, or there is no usable source at all. */
    data object NotStarted : VoicePackNotice
    data class Imported(val result: ImportResult) : VoicePackNotice
    data object DeleteFailed : VoicePackNotice
    data object Copied : VoicePackNotice
    /** The "Download through mirror" switch was not saved. */
    data object MirrorSaveFailed : VoicePackNotice
}

/** The install operations the voice pack cards need; in the app they are [VoicePackInstaller] plus [VoicePackStore], and tests substitute fakes. */
interface VoicePackOps {
    /** The packs in the manifest (engines and model families the current version recognises). */
    val packs: List<VoicePackEntry>
    /** Whether this device can run this pack (the engine recognises this model family and the processor architecture is supported). */
    fun runnable(entry: VoicePackEntry): Boolean
    fun status(entry: VoicePackEntry): VoicePackStatus
    fun preflight(entry: VoicePackEntry): Preflight
    fun download(entry: VoicePackEntry): Boolean
    fun progress(entry: VoicePackEntry): StateFlow<DownloadProgress>
    fun cancel(entry: VoicePackEntry)
    suspend fun delete(entry: VoicePackEntry)
    suspend fun import(entry: VoicePackEntry, inputs: List<ImportInput>): ImportResult
    fun downloadUrls(entry: VoicePackEntry): String
    /** Downloads go through the mirror first (the same setting as "Download using mirror" on the About page, shared by app updates and voice packs). */
    val mirrorEnabled: StateFlow<Boolean>
    /** Changes this switch; returns false if it was not saved. It writes a file, so do not call it on the main thread. */
    fun setMirrorEnabled(on: Boolean): Boolean
}

/**
 * The state and actions of the "Offline voice packs" section in settings. [recommended] is the pack recommended for the current UI language (see [OnDeviceLanguage.recommended]),
 * placed first. When the device cannot run any pack [visible] is false and the whole section is not shown.
 * A download starts only when the user taps: [download] first goes through [VoicePackOps.preflight], with insufficient space only hinted at and a metered network asked about first ([prompt]).
 * The card state is read from the files (not pushed): it is recalculated when the download progress changes, when an import or delete finishes, and on [refresh] (the page coming back to the foreground), done on [io].
 */
class VoicePacksViewModel(
    private val ops: VoicePackOps,
    private val recommended: VoicePackEntry?,
    private val scope: CoroutineScope,
    private val copy: (String) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val packs = ops.packs.filter(ops::runnable)
        .sortedBy { if (it.id == recommended?.id) 0 else 1 }

    val visible: Boolean get() = packs.isNotEmpty()

    private val tick = MutableStateFlow(0)
    private val importing = MutableStateFlow(emptySet<String>())

    private val _prompt = MutableStateFlow<VoicePackPrompt?>(null)
    val prompt: StateFlow<VoicePackPrompt?> = _prompt.asStateFlow()

    private val _notice = MutableStateFlow<VoicePackNotice?>(null)
    val notice: StateFlow<VoicePackNotice?> = _notice.asStateFlow()

    val cards: StateFlow<List<VoicePackCard>> =
        if (packs.isEmpty()) MutableStateFlow(emptyList())
        else combine(combine(packs.map(ops::progress)) { it.toList() }, tick, importing) { progress, _, busy -> progress to busy }
            .map { (progress, busy) -> build(progress, busy) }
            .flowOn(io)
            .stateIn(scope, SharingStarted.Eagerly, build(packs.map { ops.progress(it).value }, emptySet()))

    private fun build(progress: List<DownloadProgress>, busy: Set<String>): List<VoicePackCard> =
        packs.mapIndexed { i, entry ->
            val status = ops.status(entry)
            val p = progress[i]
            val shown = when (p.phase) {
                DownloadPhase.Downloading, DownloadPhase.Paused -> p
                // Download failed: the hint stays until it is installed, and it can be retried
                DownloadPhase.Failed -> p.takeIf { status != VoicePackStatus.Installed }
                DownloadPhase.Idle, DownloadPhase.Ready -> null
            }
            VoicePackCard(entry, status, shown, entry.id == recommended?.id, importing = entry.id in busy)
        }

    /** Called when the page comes back to the foreground: files may have been deleted or installed elsewhere. */
    fun refresh() = tick.update { it + 1 }

    fun download(entry: VoicePackEntry) {
        _notice.value = null
        when (val p = ops.preflight(entry)) {
            Preflight.Ready -> start(entry)
            is Preflight.ConfirmMetered -> _prompt.value = VoicePackPrompt.Metered(entry, p.bytes)
            is Preflight.NoSpace -> _notice.value = VoicePackNotice.NoSpace(p.needed, p.free)
            Preflight.UnsupportedDevice -> _notice.value = VoicePackNotice.Unsupported
        }
    }

    fun confirmMetered() {
        val p = _prompt.value as? VoicePackPrompt.Metered ?: return
        _prompt.value = null
        start(p.entry)
    }

    fun dismissPrompt() {
        _prompt.value = null
    }

    fun dismissNotice() {
        _notice.value = null
    }

    private fun start(entry: VoicePackEntry) {
        if (!ops.download(entry)) _notice.value = VoicePackNotice.NotStarted
    }

    fun cancel(entry: VoicePackEntry) {
        ops.cancel(entry)
        refresh()
    }

    fun delete(entry: VoicePackEntry) {
        _notice.value = null
        scope.launch {
            try {
                ops.delete(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notice.value = VoicePackNotice.DeleteFailed
            }
            refresh()
        }
    }

    fun import(entry: VoicePackEntry, inputs: List<ImportInput>) {
        _notice.value = null
        importing.update { it + entry.id }
        scope.launch {
            val result = try {
                ops.import(entry, inputs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ImportResult.Failed(e)
            } finally {
                importing.update { it - entry.id }
            }
            _notice.value = VoicePackNotice.Imported(result)
            refresh()
        }
    }

    /** Downloads go through the mirror first: used when GitHub is very slow or unreachable. */
    val mirrorEnabled: StateFlow<Boolean> get() = ops.mirrorEnabled

    fun setMirrorEnabled(on: Boolean) {
        scope.launch(io) {
            if (!ops.setMirrorEnabled(on)) _notice.value = VoicePackNotice.MirrorSaveFailed
        }
    }

    fun copyUrls(entry: VoicePackEntry) {
        copy(ops.downloadUrls(entry))
        _notice.value = VoicePackNotice.Copied
    }

    companion object {
        /** The one in the app: the manifest, the storage and the installer are the one shared in the process; the recommendation follows the current UI language. */
        fun forApp(context: Context, scope: CoroutineScope, copy: (String) -> Unit): VoicePacksViewModel {
            val ops = AppVoicePackOps.from(context)
            val recommended = ops.catalog?.let { OnDeviceLanguage.recommended(it, AppLanguage.current(context)) }
            return VoicePacksViewModel(ops, recommended, scope, copy)
        }
    }
}

/** The App implementation of [VoicePackOps]. When the manifest cannot be read there is no pack at all (the whole section is not shown). */
internal class AppVoicePackOps(
    val catalog: VoicePackCatalog?,
    private val store: VoicePackStore?,
    private val environment: VoiceModelEnvironment,
    private val installer: () -> VoicePackInstaller,
    private val mirrors: UpdateMirrorStore,
) : VoicePackOps {
    override val packs: List<VoicePackEntry> = catalog?.packs.orEmpty()
    override fun runnable(entry: VoicePackEntry) = environment.runsVoicePack(entry)
    override fun status(entry: VoicePackEntry) = store?.status(entry) ?: VoicePackStatus.NotInstalled
    override fun preflight(entry: VoicePackEntry) = installer().preflight(entry)
    override fun download(entry: VoicePackEntry) = installer().download(entry)
    override fun progress(entry: VoicePackEntry) = installer().progress(entry)
    override fun cancel(entry: VoicePackEntry) = installer().cancel(entry)
    override suspend fun delete(entry: VoicePackEntry) = installer().delete(entry)
    override suspend fun import(entry: VoicePackEntry, inputs: List<ImportInput>) = installer().import(entry, inputs)
    override fun downloadUrls(entry: VoicePackEntry) = installer().downloadUrls(entry)
    override val mirrorEnabled: StateFlow<Boolean> get() = mirrors.enabled
    override fun setMirrorEnabled(on: Boolean) = mirrors.setEnabled(on) == null

    companion object {
        fun from(context: Context): AppVoicePackOps {
            val env = VoiceModelEnvironment.get(context)
            val mirrors = (context.applicationContext as AiraApp).updateMirrors.also { it.ensureLoaded() }
            return AppVoicePackOps(env.voicePackCatalogOrNull(), env.voicePacks, env, { VoicePackInstaller.get(context) }, mirrors)
        }
    }
}

/** The manifest; null when there is no voice pack environment (tests) or the manifest cannot be read. */
internal fun VoiceModelEnvironment.voicePackCatalogOrNull(): VoicePackCatalog? = try {
    voicePackCatalog?.invoke()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/** Whether this device can run [entry]: it has its engine, the engine recognises this model family, and the processor architecture is supported. */
internal fun VoiceModelEnvironment.runsVoicePack(entry: VoicePackEntry): Boolean =
    voicePackBackends?.find(entry.backend)?.let { it.supports(entry.family) && it.abiSupported() } == true

/** There is a voice pack that can run on this device: the "Offline voice packs" section, the entry on the selection page and the "Download offline voice pack" hint all show by it. */
internal fun VoiceModelEnvironment.hasRunnableVoicePacks(): Boolean =
    voicePackCatalogOrNull()?.packs?.any(::runsVoicePack) == true

/**
 * This item in the selection list is a local voice pack whose files are not there (restored from a backup, or deleted): marked "needs a download", the choice is kept, and after downloading there is no need to choose again.
 * Only whether the files are there is looked at (an old version also counts and can still be used), and checksums are not computed.
 */
internal fun VoiceModelEnvironment.voicePackNeedsDownload(ref: VoiceModelRef): Boolean {
    if (!OnDeviceCatalog.isOnDevice(ref)) return false
    val store = voicePacks ?: return false
    val entry = voicePackCatalogOrNull()?.entry(ref.modelId) ?: return true
    return store.installedAny(entry) == null
}
