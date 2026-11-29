package com.ganguydhrubo.aira.voice.ui

import android.content.Context
import android.content.res.Configuration
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.i18n.tr
import java.util.Locale

/** The UI has a translation for this language: the sample sentence can be spoken in the voice's own language. */
internal fun hasUiTranslation(locale: Locale): Boolean {
    val code = AppLanguage.modernCode(locale.language)
    return code.isNotEmpty() && AppLanguage.entries.any { it.language == code }
}

/**
 * The sentence for preview / testing, from the string resource voice_try_sample. When the voice carries a language and the UI has a translation for that language, that language is used,
 * otherwise (no language given, the UI lacks that language) the current UI language is used, and no sentence is hard-coded in the code for any language.
 */
internal fun voiceSample(context: Context, voiceLocale: Locale? = null): String {
    val locale = voiceLocale?.takeIf(::hasUiTranslation) ?: return tr(R.string.voice_try_sample)
    val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
    return context.createConfigurationContext(config).getString(R.string.voice_try_sample)
}
