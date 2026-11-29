package com.ganguydhrubo.aira.voice.ondevice

import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment
import java.util.Locale

/**
 * Which voice pack "Automatic" picks when the phone's built-in recognition cannot be used: the one recommended for this recognition language is used if installed,
 * otherwise the first installed one in the manifest (when the model does not support the language it judges for itself), and null if none is installed.
 * Asked here only when the phone's built-in recognition cannot be used (see [com.ganguydhrubo.aira.voice.SpeechResolver]).
 */
object OnDeviceAuto {

    /**
     * [speechTag] is the recognition language (BCP-47), converted to a UI language to find the recommendation; when not given [app] is used (the system language when following the system).
     * [installed] judges whether a pack can be used directly.
     */
    fun pick(
        speechTag: String?,
        app: AppLanguage,
        catalog: VoicePackCatalog,
        installed: (VoicePackEntry) -> Boolean,
    ): VoicePackEntry? {
        val language = speechTag?.takeIf { it.isNotBlank() }?.let { OnDeviceLanguage.appLanguageFor(Locale.forLanguageTag(it)) } ?: app
        val recommended = OnDeviceLanguage.recommended(catalog, language)
        if (recommended != null && installed(recommended)) return recommended
        return catalog.packs.firstOrNull(installed)
    }

    /**
     * What "installed" means in the app: the files are there (an old version also counts, and can still be used), this device can run its engine, and it is registered in the voice catalog.
     * It looks only at the catalog and the file sizes and does not compute checksums, since the UI calls it every time it takes a card label. null when there is no voice pack environment (tests) or the manifest cannot be read.
     */
    fun installedPack(environment: VoiceModelEnvironment, speechTag: String?): String? {
        val store = environment.voicePacks ?: return null
        val backends = environment.voicePackBackends ?: return null
        val catalog = try {
            environment.voicePackCatalog?.invoke()
        } catch (_: Exception) {
            null
        } ?: return null
        val registered = environment.catalog.state.value.models
            .filter { it.serviceId == OnDeviceCatalog.SERVICE_ID }
            .mapTo(HashSet()) { it.id }
        return pick(speechTag, AppLanguage.System, catalog) { entry ->
            entry.id in registered &&
                backends.find(entry.backend)?.abiSupported() == true &&
                store.installedAny(entry) != null
        }?.id
    }
}
