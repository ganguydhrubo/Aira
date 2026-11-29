package com.ganguydhrubo.aira.settings.ui.models

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.trPlural

/**
 * Wording in the model settings' key pool text that depends on the number of keys (pure functions, easy to test).
 * Static text written only once is used directly in the UI via stringResource.
 */
object KeyPoolCopy {
    /** "N keys"; other wordings with a count refer to it, each language follows its own plural rules. */
    fun keys(count: Int): String = trPlural(R.plurals.model_keys_count, count)

    /** Title of the key area in the provider details: one for no Key set, one Key, several Keys. */
    fun sectionTitle(count: Int): String = when (count) {
        0 -> tr(R.string.model_keys_title)
        1 -> tr(R.string.model_keys_pool_one)
        else -> tr(R.string.model_keys_pool_many, keys(count))
    }

    /** Footnote under the key area: with one Key it suggests adding more, with several it explains the rotation rule; none when no Key is set. */
    fun footerNote(count: Int): String? = when {
        count > 1 -> tr(R.string.model_keys_rotate_note)
        count == 1 -> tr(R.string.model_keys_add_more_note)
        else -> null
    }

    /** Feedback when several Keys are pasted in the Add Key dialog. */
    fun detectedAdd(count: Int): String = tr(R.string.model_keys_detected_add, keys(count))

    /** Feedback when several Keys are pasted in the Replace Key dialog. */
    fun detectedChange(count: Int): String = trPlural(R.plurals.model_keys_detected_change, count)

    /** Feedback when several Keys are pasted in the Key field of the setup wizard. */
    fun detectedSetup(count: Int): String = tr(R.string.model_keys_detected_setup, keys(count))

    /** Confirm button of the Add Key dialog: with several Keys it states the count, with one it is just "Save". */
    fun addConfirm(count: Int, save: String): String =
        if (count > 1) trPlural(R.plurals.model_key_add_count, count) else save

    /** Subtitle of a provider list row: when the pool has several Keys the key pool note follows [line]; with at most one Key it is just [line]. */
    fun providerLine(line: String, count: Int): String =
        if (count > 1) tr(R.string.model_provider_line_pool, line, keys(count)) else line

    /**
     * Subtitle of the provider entry: three cases, no provider connected, several Keys in the pool, only the provider count.
     * The provider count follows the current language's plural rules; with only one provider but several Keys in the pool it is no longer written as "1 providers".
     */
    fun providersSubtitle(providers: Int, keysInPool: Int): String {
        if (providers == 0) return tr(R.string.model_providers_none)
        val count = trPlural(R.plurals.models_providers_count, providers)
        return if (keysInPool > 1) tr(R.string.model_providers_keys_in_pool, count, keys(keysInPool)) else count
    }
}
