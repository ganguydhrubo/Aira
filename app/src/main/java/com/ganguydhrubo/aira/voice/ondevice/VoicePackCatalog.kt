package com.ganguydhrubo.aira.voice.ondevice

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One file in a voice pack. [url] is this file's absolute upstream address (such as the licence text); when absent the upstream address is the pack's [VoicePackEntry.upstream] plus the file name. */
@Serializable
data class VoicePackFile(
    val name: String,
    val role: String,
    val size: Long,
    val sha256: String,
    val url: String? = null,
)

@Serializable
data class VoicePackLicense(val name: String, val file: String, val attribution: String)

/** A downloadable offline recognition voice pack. [backend] + [family] decide which recognition engine loads it. */
@Serializable
data class VoicePackEntry(
    val id: String,
    val version: Int,
    val backend: String,
    val family: String,
    val displayName: String,
    val languages: List<String>,
    val recommendedFor: List<String>,
    val files: List<VoicePackFile>,
    val license: VoicePackLicense,
    val upstream: String,
) {
    /** The total bytes of all files added together (download size, space used). */
    val totalBytes: Long get() = files.sumOf { it.size }
}

/**
 * The voice pack manifest shipped with the APK (`assets/voice-models/catalog.json`). It keeps only the engines and model families the current version recognises,
 * and packs and fields added in a newer manifest do not affect parsing.
 */
class VoicePackCatalog(val release: String, val packs: List<VoicePackEntry>) {

    fun entry(id: String): VoicePackEntry? = packs.firstOrNull { it.id == id }

    /** The address on the release page: files in the Release are stored flat as "pack id--file name". Downloads prefer here. */
    fun releaseUrl(entry: VoicePackEntry, file: VoicePackFile): String = release + entry.id + "--" + file.name

    /** The original upstream address: used when the file carries an absolute address, otherwise it is the pack's upstream directory plus the file name. Falls back here when the Release cannot be fetched. */
    fun upstreamUrl(entry: VoicePackEntry, file: VoicePackFile): String = file.url ?: (entry.upstream + file.name)

    @Serializable
    private data class Manifest(val schema: Int, val release: String, val packs: List<VoicePackEntry>)

    companion object {
        const val SCHEMA = 1
        const val ASSET = "voice-models/catalog.json"

        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Parses the manifest; [supported] judges whether a certain engine / model family can run at present, and packs that cannot run are not listed.
         * When a pack id or some file name is not a safe single-segment name ([isSafeName]), that pack is also not listed: the id and file names are spliced directly into
         * the install directory and the paths that downloads and imports write to; only this one pack is hidden, and other packs work as usual.
         * The manifest is shipped together with the APK, and a structure version mismatch is a packaging error, thrown directly as [IllegalStateException].
         */
        fun parse(json: String, supported: (backend: String, family: String) -> Boolean): VoicePackCatalog {
            val m = this.json.decodeFromString<Manifest>(json)
            check(m.schema == SCHEMA) { "voice-pack catalog schema ${m.schema}, expected $SCHEMA" }
            return VoicePackCatalog(m.release, m.packs.filter { p ->
                supported(p.backend, p.family) && isSafeName(p.id) && p.files.all { isSafeName(it.name) }
            })
        }

        /** A name that can be used directly as one path segment: non-empty, not `.` or `..`, and containing no `/` or `\`. */
        fun isSafeName(name: String): Boolean =
            name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name

        fun load(context: Context, supported: (backend: String, family: String) -> Boolean): VoicePackCatalog =
            parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }, supported)
    }
}
