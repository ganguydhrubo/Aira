package com.ganguydhrubo.aira.i18n

import android.content.res.Resources
import com.ganguydhrubo.aira.R
import java.util.Locale
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/**
 * Where UI text comes from. In the App it is Android resources fetched by App language ([ResourceTexts]); in JVM unit tests it is swapped for an implementation that reads the resource files directly.
 * Wherever Compose can use stringResource it is used as usual; this is for code that computes text outside the UI (status wording, notifications, services, the data of the floating capsule).
 */
interface UiTexts {
    fun string(@StringRes id: Int, args: Array<out Any?>): String
    fun plural(@PluralsRes id: Int, count: Int, args: Array<out Any?>): String
}

/** The [UiTexts] in use in the process right now: installed when the App starts. */
object UiText {
    @Volatile
    var source: UiTexts? = null

    internal fun require(): UiTexts = source ?: error("UiText.source is not installed")
}

/** Get one piece of UI text; with [args] they are filled in by format (the same as Resources.getString). */
fun tr(@StringRes id: Int, vararg args: Any?): String = UiText.require().string(id, args)

/** Get one piece of UI text that varies with quantity; when [args] is not given, [count] is filled in as the only argument. */
fun trPlural(@PluralsRes id: Int, count: Int, vararg args: Any?): String = UiText.require().plural(id, count, args)

/** The Android resources implementation; [resources] is fetched each time, so it follows when the language changes. */
class ResourceTexts(private val resources: () -> Resources) : UiTexts {
    override fun string(id: Int, args: Array<out Any?>): String =
        if (args.isEmpty()) resources().getString(id) else resources().getString(id, *args)

    override fun plural(id: Int, count: Int, args: Array<out Any?>): String =
        resources().getQuantityString(id, count, *(if (args.isEmpty()) arrayOf(count) else args))
}

/** The Locale for the UI language: the names of weekdays and months are written by it. */
fun uiLocale(): Locale = Locale.forLanguageTag(tr(R.string.ui_locale))
