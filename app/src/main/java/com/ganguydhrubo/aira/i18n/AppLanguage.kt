package com.ganguydhrubo.aira.i18n

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.util.ULocale
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The language of the App's UI: follow the system, or pick one of those below. In resources English is the default (`values/`), Arabic is in `values-ar/`,
 * and every other language is in `values-<language>/` (Indonesian keeps Android's old code `values-in/`). Android picks resources by language and script,
 * so with "follow the system" the system language is shown if it has a translation and English if not; any string missing in a language is also shown in English.
 *
 * From Android 13 it is managed by the system's "App language" (LocaleManager): the system remembers the choice, applies it to the whole process and rebuilds the UI,
 * and the "App language" in system settings and the switch here are the same value. Android 11 and 12 do not have this, so it is recorded locally here,
 * applied through [wrap] to the UI's Context and through [resources] to the places outside the UI that fetch text, and the current UI is rebuilt after a change.
 */
enum class AppLanguage(val tag: String?, val speechTag: String?) {
    System(null, null),
    Arabic("ar", "ar-MA"),
    Persian("fa", "fa-IR"),
    English("en", "en-US"),
    Japanese("ja", "ja-JP"),
    Korean("ko", "ko-KR"),
    Spanish("es", "es-ES"),
    Portuguese("pt", "pt-BR"),
    Russian("ru", "ru-RU"),
    Indonesian("id", "id-ID"),
    Turkish("tr", "tr-TR"),
    Vietnamese("vi", "vi-VN");

    /** The language code (without script and region); null when following the system. */
    val language: String? get() = tag?.let { Locale.forLanguageTag(it).language.let(::modernCode) }

    companion object {
        private const val PREFS = "app_language"
        private const val KEY_TAG = "tag"
        private const val KEY_PROMPTED = "language_prompted"

        /** Whether the first-time/update language choice prompt has been shown to the user. */
        fun hasPrompted(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PROMPTED, false)

        /** Marked as prompted or set, so it no longer pops up to ask on its own. */
        fun markPrompted(context: Context) {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_PROMPTED, true).apply()
        }

        /** The language chosen on Android 12 and earlier; null means follow the system. Read once in the process and updated when changed. */
        @Volatile
        private var legacyTag: String? = null
        @Volatile
        private var legacyLoaded = false

        /** Resources built for the chosen language on Android 12 and earlier, following the language changes. */
        @Volatile
        private var cached: Pair<String, Resources>? = null

        private val systemManaged get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        fun current(context: Context): AppLanguage = fromTag(
            if (systemManaged) {
                context.getSystemService(LocaleManager::class.java).applicationLocales.takeUnless { it.isEmpty }?.get(0)?.toLanguageTag()
            } else {
                legacy(context)
            },
        )

        /**
         * The language actually in effect: a chosen language is returned directly; when following the system it is mapped from the system's current language to one of the supported items
         * (a language that is not supported falls back to English). For places that write the UI's parking notes, language instructions and the like and need
         * a definite language tag but cannot get the user's explicit choice, so that "follow the system" is not taken to be some other language.
         */
        fun resolved(context: Context): AppLanguage {
            val cur = current(context)
            if (cur != System) return cur
            return fromTag(Locale.getDefault().toLanguageTag())
        }

        /** Which item a language tag corresponds to: see [fromTag]; when the tag does not state a script, it is filled in the common ICU way. */
        fun fromTag(tag: String?): AppLanguage = fromTag(tag) { ULocale.addLikelySubtags(ULocale.forLanguageTag(it)).script }

        /**
         * Languages are matched by language code against the items (region ignored), and one that does not match is English;
         * [likelyScript] is kept for the callers that supply a script.
         */
        internal fun fromTag(tag: String?, likelyScript: (String) -> String): AppLanguage {
            if (tag.isNullOrEmpty()) return System
            val l = Locale.forLanguageTag(tag)
            val code = modernCode(l.language)
            return entries.firstOrNull { it.tag != null && it.language == code } ?: English
        }

        /** On Android java.util.Locale still gives old codes for a few languages (Indonesian is in, Hebrew is iw...); they are unified into the current codes before comparing. */
        internal fun modernCode(language: String): String = when (language) {
            "in" -> "id"
            "iw" -> "he"
            "ji" -> "yi"
            else -> language
        }

        /** Change language and rebuild the UI. From Android 13 it is left to the system (which rebuilds itself); before that it is recorded locally and the UI containing [context] is rebuilt. */
        fun set(context: Context, language: AppLanguage) {
            markPrompted(context)
            if (systemManaged) {
                context.getSystemService(LocaleManager::class.java).applicationLocales =
                    language.tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
                return
            }
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TAG, language.tag).commit()
            legacyTag = language.tag
            legacyLoaded = true
            cached = null
            applyDefaultLocale(context)
            context.activity()?.recreate()
        }

        /** Called at App start: when a language was chosen on Android 12 and earlier, also switch the process's default Locale (the format of dates and numbers) to it. */
        fun applyDefaultLocale(context: Context) {
            if (systemManaged) return
            val locales = legacyLocales(context) ?: Resources.getSystem().configuration.locales
            Locale.setDefault(locales[0])
        }

        /** A Context with the App language applied: used in an Activity's attachBaseContext and where a non-Activity builds UI. From Android 13 it is returned as is. */
        fun wrap(base: Context): Context {
            val locales = legacyLocales(base) ?: return base
            return base.createConfigurationContext(Configuration().apply { setLocales(locales) })
        }

        /**
         * Resources used for fetching text outside the UI: they follow the App language. From Android 13 another copy is also built from the application language the system recorded,
         * not using the Application's resources directly: when the process is not started the normal way by the system for the App (such as a test start), that copy of the resources is still in the system language.
         */
        fun resources(app: Context): Resources {
            val tag = if (systemManaged) {
                app.getSystemService(LocaleManager::class.java).applicationLocales.takeUnless { it.isEmpty }?.toLanguageTags()
            } else {
                legacy(app)
            }
            if (tag == null) return app.resources
            cached?.takeIf { it.first == tag }?.let { return it.second }
            val r = app.createConfigurationContext(Configuration().apply { setLocales(LocaleList.forLanguageTags(tag)) }).resources
            cached = tag to r
            return r
        }

        private fun legacyLocales(context: Context): LocaleList? =
            if (systemManaged) null else legacy(context)?.let(LocaleList::forLanguageTags)

        private fun legacy(context: Context): String? {
            if (!legacyLoaded) {
                legacyTag = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TAG, null)
                legacyLoaded = true
            }
            return legacyTag
        }

        private fun Context.activity(): Activity? {
            var c: Context? = this
            while (c is ContextWrapper) {
                if (c is Activity) return c
                c = c.baseContext
            }
            return null
        }
    }
}
