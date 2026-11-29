package com.ganguydhrubo.aira.voice.ondevice

import java.io.File

/** An on-device inference backend, such as sherpa-onnx. Found by the pack's [VoicePackEntry.backend] in the manifest. */
interface OnDeviceSttBackend {
    /** Corresponds to the manifest's `backend` field, such as `sherpa-onnx`. */
    val id: String

    /** Whether this backend recognises this kind of model ([VoicePackEntry.family]). */
    fun supports(family: String): Boolean

    /** Whether this device can run it (processor architecture). */
    fun abiSupported(): Boolean

    /** Loads one installed and verified pack; on failure throws [OnDeviceSttException]. May be slow, so call it on a background thread. */
    fun load(pack: InstalledVoicePack, options: EngineOptions): OnDeviceSttEngine
}

/** A loaded model, resident in memory until [close]. */
interface OnDeviceSttEngine : AutoCloseable {
    /** 16 kHz mono PCM in, text out. [language] is the ISO 639 language part, and null means auto-detect. */
    suspend fun transcribe(pcm: ShortArray, language: String?): String
}

data class EngineOptions(val threads: Int) {
    companion object {
        /** The thread count is the smaller of the CPU core count and 4. */
        fun default() = EngineOptions(minOf(Runtime.getRuntime().availableProcessors(), 4))
    }
}

/** One pack in the manifest plus its install location; files are taken by role for the path, not by file name. */
data class InstalledVoicePack(val entry: VoicePackEntry, val dir: File) {
    /** The file for [role]; when the pack in the manifest has no such role it throws [OnDeviceSttException.Kind.Missing]. */
    fun file(role: String): File {
        val f = entry.files.firstOrNull { it.role == role }
            ?: throw OnDeviceSttException(OnDeviceSttException.Kind.Missing, "voice pack ${entry.id} has no '$role' file")
        return File(dir, f.name)
    }
}

/** A local recognition failure, classified by [kind], and turned into `VoiceModelError` when connected to the voice catalog. */
class OnDeviceSttException(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    /**
     * [Corrupt] is used only for load failures (the file cannot be read, the model cannot be built), and the UI lets the user download again;
     * [Failed] means the model was loaded and this decode hit something unexpected, so downloading again is no use, and the user is only asked to retry.
     */
    enum class Kind { Missing, Corrupt, OutOfMemory, Timeout, Unsupported, Failed }
}

/** The backend registry: the list is passed in at construction, and tests substitute fakes. */
class OnDeviceBackends(private val backends: List<OnDeviceSttBackend> = listOf(SherpaOnnxBackend())) {
    fun find(id: String): OnDeviceSttBackend? = backends.firstOrNull { it.id == id }

    /** There is this backend and it recognises this kind of model; used at manifest parsing to filter out packs the current version cannot run. */
    fun supports(backend: String, family: String): Boolean = find(backend)?.supports(family) == true
}
