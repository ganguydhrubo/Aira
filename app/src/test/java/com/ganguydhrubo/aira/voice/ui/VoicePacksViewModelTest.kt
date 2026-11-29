package com.ganguydhrubo.aira.voice.ui

import com.ganguydhrubo.aira.about.DownloadPhase
import com.ganguydhrubo.aira.download.DownloadProgress
import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.i18n.ResFileTexts
import com.ganguydhrubo.aira.i18n.UiText
import com.ganguydhrubo.aira.voice.SpeechEngineSpec
import com.ganguydhrubo.aira.voice.SpeechFailure
import com.ganguydhrubo.aira.voice.model.VoiceModelError
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceLanguage
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceSttException
import com.ganguydhrubo.aira.voice.ondevice.VoicePackCatalog
import com.ganguydhrubo.aira.voice.ondevice.VoicePackEntry
import com.ganguydhrubo.aira.voice.ondevice.VoicePackFile
import com.ganguydhrubo.aira.voice.ondevice.VoicePackInstaller
import com.ganguydhrubo.aira.voice.ondevice.VoicePackLicense
import com.ganguydhrubo.aira.voice.ondevice.VoicePackStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.After
import org.junit.Before

@OptIn(ExperimentalCoroutinesApi::class)
class VoicePacksViewModelTest {

    private fun entry(id: String, recommendedFor: List<String> = emptyList()) = VoicePackEntry(
        id = id, version = 1, backend = "fake", family = "f", displayName = id,
        languages = listOf("zh", "en"), recommendedFor = recommendedFor,
        files = listOf(VoicePackFile("m.onnx", "model", 100, "00".repeat(32))),
        license = VoicePackLicense("MIT", "LICENSE", "test"), upstream = "https://example.invalid/",
    )

    private class FakeOps(
        override val packs: List<VoicePackEntry>,
        var runnableIds: Set<String> = packs.map { it.id }.toSet(),
        var preflightResult: VoicePackInstaller.Preflight = VoicePackInstaller.Preflight.Ready,
    ) : VoicePackOps {
        val statuses = mutableMapOf<String, VoicePackStatus>()
        val flows = mutableMapOf<String, MutableStateFlow<DownloadProgress>>()
        val started = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        var importResult: VoicePackInstaller.ImportResult = VoicePackInstaller.ImportResult.Installed

        fun flow(id: String) = flows.getOrPut(id) { MutableStateFlow(DownloadProgress(DownloadPhase.Idle, 0, -1)) }
        override fun runnable(entry: VoicePackEntry) = entry.id in runnableIds
        override fun status(entry: VoicePackEntry) = statuses[entry.id] ?: VoicePackStatus.NotInstalled
        override fun preflight(entry: VoicePackEntry) = preflightResult
        override fun download(entry: VoicePackEntry): Boolean {
            started += entry.id
            flow(entry.id).value = DownloadProgress(DownloadPhase.Downloading, 0, entry.totalBytes)
            return true
        }
        override fun progress(entry: VoicePackEntry): StateFlow<DownloadProgress> = flow(entry.id)
        override fun cancel(entry: VoicePackEntry) {
            flow(entry.id).value = DownloadProgress(DownloadPhase.Idle, 0, -1)
        }
        override suspend fun delete(entry: VoicePackEntry) {
            deleted += entry.id
            statuses[entry.id] = VoicePackStatus.NotInstalled
        }
        override suspend fun import(entry: VoicePackEntry, inputs: List<VoicePackInstaller.ImportInput>): VoicePackInstaller.ImportResult {
            if (importResult == VoicePackInstaller.ImportResult.Installed) statuses[entry.id] = VoicePackStatus.Installed
            return importResult
        }
        override fun downloadUrls(entry: VoicePackEntry) = "https://example.invalid/${entry.id}--m.onnx"
        override val mirrorEnabled = MutableStateFlow(false)
        var mirrorSaves = true
        override fun setMirrorEnabled(on: Boolean): Boolean {
            if (mirrorSaves) mirrorEnabled.value = on
            return mirrorSaves
        }
    }

    private fun TestScope.vm(ops: VoicePackOps, recommended: VoicePackEntry? = null, copied: MutableList<String> = mutableListOf()) =
        VoicePacksViewModel(ops, recommended, backgroundScope, copy = { copied += it }, io = UnconfinedTestDispatcher(testScheduler))

    @Test fun recommendedPackFirst() = runTest(UnconfinedTestDispatcher()) {
        val packs = listOf(entry("sense", listOf("zh-Hans")), entry("whisper", listOf("tr")), entry("dolphin", listOf("vi")))
        val recommended = OnDeviceLanguage.recommended(VoicePackCatalog("https://example.invalid/", packs), AppLanguage.Turkish)
        val vm = vm(FakeOps(packs), recommended)
        val cards = vm.cards.value
        assertEquals(listOf("whisper", "sense", "dolphin"), cards.map { it.entry.id })
        assertTrue(cards.first().recommended)
        assertFalse(cards.drop(1).any { it.recommended })
    }

    @Test fun meteredConfirmationFlow() = runTest(UnconfinedTestDispatcher()) {
        val pack = entry("sense")
        val ops = FakeOps(listOf(pack), preflightResult = VoicePackInstaller.Preflight.ConfirmMetered(pack.totalBytes))
        val vm = vm(ops)
        vm.download(pack)
        // Metered network: ask first, do not start
        assertEquals(VoicePackPrompt.Metered(pack, 100), vm.prompt.value)
        assertTrue(ops.started.isEmpty())
        // Cancel: nothing is downloaded
        vm.dismissPrompt()
        assertNull(vm.prompt.value)
        assertTrue(ops.started.isEmpty())
        // Tap again and confirm: the download starts, and the card shows progress
        vm.download(pack)
        vm.confirmMetered()
        assertNull(vm.prompt.value)
        assertEquals(listOf("sense"), ops.started)
        assertEquals(DownloadPhase.Downloading, vm.cards.value.single().progress?.phase)
        // Cancel the download: the progress is gone
        vm.cancel(pack)
        assertNull(vm.cards.value.single().progress)
    }

    @Test fun mirrorSwitchWritesTheSharedSetting() = runTest(UnconfinedTestDispatcher()) {
        val ops = FakeOps(listOf(entry("sense")))
        val vm = vm(ops)
        assertFalse(vm.mirrorEnabled.value)
        vm.setMirrorEnabled(true)
        assertTrue(vm.mirrorEnabled.value)
        assertNull(vm.notice.value)
        vm.setMirrorEnabled(false)
        assertFalse(vm.mirrorEnabled.value)
    }

    @Test fun mirrorSwitchThatCannotSaveSaysSo() = runTest(UnconfinedTestDispatcher()) {
        val ops = FakeOps(listOf(entry("sense"))).apply { mirrorSaves = false }
        val vm = vm(ops)
        vm.setMirrorEnabled(true)
        assertFalse(vm.mirrorEnabled.value)
        assertEquals(VoicePackNotice.MirrorSaveFailed, vm.notice.value)
    }

    @Test fun noSpaceShowsMessageWithoutStarting() = runTest(UnconfinedTestDispatcher()) {
        val pack = entry("sense")
        val ops = FakeOps(listOf(pack), preflightResult = VoicePackInstaller.Preflight.NoSpace(needed = 500, free = 10))
        val vm = vm(ops)
        vm.download(pack)
        assertEquals(VoicePackNotice.NoSpace(500, 10), vm.notice.value)
        assertNull(vm.prompt.value)
        assertTrue(ops.started.isEmpty())
        assertNull(vm.cards.value.single().progress)
    }

    @Test fun unsupportedDeviceHidesSection() = runTest(UnconfinedTestDispatcher()) {
        val ops = FakeOps(listOf(entry("sense"), entry("whisper")), runnableIds = emptySet())
        val vm = vm(ops)
        assertFalse(vm.visible)
        assertTrue(vm.cards.value.isEmpty())
    }

    /**
     * An installed pack with corrupt content (the size is right, and the state is still Installed): "Download again" goes the same download route, and the same version overwrites the installed copy;
     * it does not go through deletion (deletion would change the choice back to "Automatic" and remove it from the fallback chain), and after downloading there is no need to choose again.
     */
    @Test fun redownloadOnInstalledPackDownloadsWithoutDeleting() = runTest(UnconfinedTestDispatcher()) {
        val pack = entry("sense")
        val ops = FakeOps(listOf(pack)).apply { statuses["sense"] = VoicePackStatus.Installed }
        val vm = vm(ops)
        assertEquals(VoicePackStatus.Installed, vm.cards.value.single().status)
        vm.download(pack)
        assertEquals(listOf("sense"), ops.started)
        assertTrue(ops.deleted.isEmpty())
        assertEquals(DownloadPhase.Downloading, vm.cards.value.single().progress?.phase)
        // Done downloading: still installed, and never deleted
        ops.flow("sense").value = DownloadProgress(DownloadPhase.Ready, 100, 100)
        assertEquals(VoicePackStatus.Installed, vm.cards.value.single().status)
        assertNull(vm.cards.value.single().progress)
        assertTrue(ops.deleted.isEmpty())
    }

    @Test fun downloadFinishingRefreshesStatus() = runTest(UnconfinedTestDispatcher()) {
        val pack = entry("sense")
        val ops = FakeOps(listOf(pack))
        val vm = vm(ops)
        vm.download(pack)
        ops.statuses["sense"] = VoicePackStatus.Installed
        ops.flow("sense").value = DownloadProgress(DownloadPhase.Ready, 100, 100)
        val card = vm.cards.value.single()
        assertEquals(VoicePackStatus.Installed, card.status)
        assertNull(card.progress)
    }

    @Test fun importDeleteAndCopyUpdateCardsAndNotices() = runTest(UnconfinedTestDispatcher()) {
        val pack = entry("sense")
        val ops = FakeOps(listOf(pack))
        val copied = mutableListOf<String>()
        val vm = vm(ops, copied = copied)

        ops.importResult = VoicePackInstaller.ImportResult.Missing(listOf("m.onnx"))
        vm.import(pack, emptyList())
        assertEquals(VoicePackNotice.Imported(VoicePackInstaller.ImportResult.Missing(listOf("m.onnx"))), vm.notice.value)
        assertEquals(VoicePackStatus.NotInstalled, vm.cards.value.single().status)

        ops.importResult = VoicePackInstaller.ImportResult.Installed
        vm.import(pack, emptyList())
        assertEquals(VoicePackStatus.Installed, vm.cards.value.single().status)

        vm.delete(pack)
        assertEquals(listOf("sense"), ops.deleted)
        assertEquals(VoicePackStatus.NotInstalled, vm.cards.value.single().status)

        vm.copyUrls(pack)
        assertEquals(listOf("https://example.invalid/sense--m.onnx"), copied)
        assertEquals(VoicePackNotice.Copied, vm.notice.value)
    }

    private var savedTexts: com.ganguydhrubo.aira.i18n.UiTexts? = null

    @Before fun saveTexts() {
        savedTexts = UiText.source
    }

    @After fun restoreTexts() {
        UiText.source = savedTexts
    }

    private fun onDeviceFailure(kind: OnDeviceSttException.Kind) =
        VoiceCopy.failure(SpeechFailure.Provider(VoiceModelError.from(OnDeviceSttException(kind, "native detail"), packId = "p")))

    @Test fun onDeviceFailureShowsCorruptPackCopy() {
        UiText.source = ResFileTexts.english
        assertEquals("The voice pack is damaged. Please download it again.", onDeviceFailure(OnDeviceSttException.Kind.Corrupt))
        // A corrupt pack inside another error (the wrapper of a load failure) is also recognised
        val wrapped = VoiceModelError.OnDeviceFailed("On-device recognition failed", RuntimeException(OnDeviceSttException(OnDeviceSttException.Kind.Corrupt, "bad")))
        assertEquals("The voice pack is damaged. Please download it again.", VoiceCopy.failure(SpeechFailure.Provider(wrapped)))
        UiText.source = ResFileTexts.english
        assertFalse(onDeviceFailure(OnDeviceSttException.Kind.Corrupt).contains("native detail"))
        // A local voice pack is not installed: the same sentence as when the session cannot open
        assertEquals(VoiceCopy.unavailable(SpeechEngineSpec.Why.VoicePackMissing), VoiceCopy.failure(SpeechFailure.Provider(VoiceModelError.PackMissing("x"))))
    }

    /** Timeout, out of memory, device cannot run it, decode error, cancel, model released: downloading again is no use, it only says please retry, and does not expose the English cause either. */
    @Test fun otherOnDeviceFailuresShowGenericRetryCopy() {
        UiText.source = ResFileTexts.english
        for (kind in listOf(OnDeviceSttException.Kind.Timeout, OnDeviceSttException.Kind.OutOfMemory, OnDeviceSttException.Kind.Unsupported, OnDeviceSttException.Kind.Failed)) {
            assertEquals(kind.name, "Offline recognition failed. Try again.", onDeviceFailure(kind))
        }
        val plain = listOf(
            VoiceModelError.OnDeviceFailed("On-device recognition took longer than 30000 ms"),
            VoiceModelError.OnDeviceFailed("On-device recognition was cancelled", kotlinx.coroutines.CancellationException("x")),
            VoiceModelError.OnDeviceFailed("On-device model was released", IllegalStateException("released")),
        )
        plain.forEach { assertEquals(it.detail, "Offline recognition failed. Try again.", VoiceCopy.failure(SpeechFailure.Provider(it))) }
        UiText.source = ResFileTexts.english
        val english = onDeviceFailure(OnDeviceSttException.Kind.Timeout)
        assertFalse(english.contains("native detail"))
        assertFalse(english == VoiceCopy.failure(SpeechFailure.Provider(VoiceModelError.from(OnDeviceSttException(OnDeviceSttException.Kind.Corrupt, "x"), "p"))))
    }

    @Test fun voicePackHintActionOnlyForNoEngineCases() {
        assertTrue(VoiceCopy.offersVoicePacks(SpeechEngineSpec.Why.NoSystemNoModel))
        assertTrue(VoiceCopy.offersVoicePacks(SpeechEngineSpec.Why.SystemNoResponse))
        assertTrue(VoiceCopy.offersVoicePacks(SpeechEngineSpec.Why.VoicePackMissing))
        assertFalse(VoiceCopy.offersVoicePacks(SpeechEngineSpec.Why.Off))
        assertFalse(VoiceCopy.offersVoicePacks(SpeechEngineSpec.Why.OnDeviceUnsupported))
    }
}
