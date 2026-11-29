package com.ganguydhrubo.aira.cap.web.cdp

import com.ganguydhrubo.aira.i18n.AppLanguage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Which language the web requests in. When the user chose an interface language in Aira, the web is requested in that one too (the Accept-Language request header,
 * and the engine also makes navigator.language(s) follow it); when following the system nothing is touched and the engine sends the string the system gives.
 * Set through the acceptLanguage of `Emulation.setUserAgentOverride`: desktop adds it onto the desktop identity ([withLanguage]),
 * and mobile needs an override that copies the default mobile identity with only the language added ([mobileOverride]), with UA and UA-CH both unchanged.
 * JS Intl formatting is not changed (`Emulation.setLocaleOverride` is one for the whole render process, tabs would fight over setting it and one tab disconnecting would revoke it), and it still follows the system.
 */
object PageLanguage {
    /**
     * The language list for a language tag (completed, such as en-Latn-US): one with a region is written as "language-region,language",
     * the script is not written (many sites recognise only "language-region"); one without a region is written as the language only. Other languages are not appended.
     * Only the list is given, no q values: the engine sets navigator.languages from this list and adds q values to the request header item by item itself, so writing them would duplicate.
     * Android's Locale gives old codes (in) for Indonesian and a few other languages, while sites recognise the current codes (id), so they are converted before writing.
     */
    fun acceptLanguage(tag: String): String {
        val l = Locale.forLanguageTag(tag)
        val lang = AppLanguage.modernCode(l.language.ifEmpty { return tag })
        return if (l.country.isEmpty()) lang else "$lang-${l.country},$lang"
    }

    /** Adds the language to a UA override; when [acceptLanguage] is null (following the system) it is returned as is. */
    fun withLanguage(override: JsonObject, acceptLanguage: String?): JsonObject =
        if (acceptLanguage == null) override else JsonObject(override + ("acceptLanguage" to JsonPrimitive(acceptLanguage)))

    /**
     * The parameters of `Emulation.setUserAgentOverride` for mobile. When following the system it is an empty UA, that is, revoking the override and going back to the default identity in WebView settings;
     * when a language is chosen the default identity is copied: [defaultUa] is WebView's default UA, [metadata] is the default UA-CH taken before the settings were changed (in CDP shape).
     * When the system cannot get the default UA-CH (an old WebView) only the UA is carried, and then the UA-CH the page reads may be incomplete.
     */
    fun mobileOverride(defaultUa: String, metadata: JsonObject?, acceptLanguage: String?): JsonObject = buildJsonObject {
        if (acceptLanguage == null || defaultUa.isEmpty()) {
            put("userAgent", "")
            return@buildJsonObject
        }
        put("userAgent", defaultUa)
        put("acceptLanguage", acceptLanguage)
        metadata?.let { put("userAgentMetadata", it) }
    }
}
