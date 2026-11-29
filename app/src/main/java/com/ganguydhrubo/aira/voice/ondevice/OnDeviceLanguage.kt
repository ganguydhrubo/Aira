package com.ganguydhrubo.aira.voice.ondevice

import com.ganguydhrubo.aira.i18n.AppLanguage
import java.util.Locale

/** The mapping between speech recognition language tags and offline model language codes, and the recommendation of voice packs by UI language. */
object OnDeviceLanguage {

    /** Some models (Whisper) still use old codes: Hebrew iw, Javanese jw. */
    private val modelAliases = mapOf("he" to "iw", "jv" to "jw")

    /** The language part of a language tag (script and region removed), with old codes changed to current ones: `ja-JP` -> `ja`, `in-ID` -> `id`. */
    fun languagePart(speechTag: String?): String? {
        if (speechTag.isNullOrBlank()) return null
        return Locale.forLanguageTag(speechTag).language.takeIf { it.isNotEmpty() }?.let(AppLanguage::modernCode)
    }

    /** The language code for the model; null when the model does not support this language or no language was given, meaning the model judges for itself. */
    fun pick(speechTag: String?, languages: List<String>): String? {
        val code = languagePart(speechTag) ?: return null
        if (code in languages) return code
        return modelAliases[code]?.takeIf { it in languages }
    }

    /** The voice pack recommended by UI language; when following the system, [system] is converted to a supported UI language (an unsupported one falls to English). */
    fun recommended(catalog: VoicePackCatalog, app: AppLanguage, system: Locale = Locale.getDefault()): VoicePackEntry? {
        val tag = (if (app == AppLanguage.System) appLanguageFor(system) else app).tag ?: return null
        return catalog.packs.firstOrNull { tag in it.recommendedFor }
    }

    /**
     * The UI language for [system], consistent with the result of [AppLanguage.resolved] when following the system, but needing no Context and not depending on ICU:
     * for a language that needs a script and has none written, TW, HK and MO use Traditional, and the rest use Simplified.
     */
    internal fun appLanguageFor(system: Locale): AppLanguage =
        AppLanguage.fromTag(system.toLanguageTag()) { tag ->
            if (Locale.forLanguageTag(tag).country in setOf("TW", "HK", "MO")) "Hant" else "Hans"
        }
}
