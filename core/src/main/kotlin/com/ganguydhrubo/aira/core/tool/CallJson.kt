package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.net.UrlHost
import com.ganguydhrubo.aira.core.screen.observation.Place
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Call arguments; when not a JSON object they are treated as empty arguments (the tool layer will reject them). */
internal fun parseArgs(json: String): JsonObject = try {
    Json.parseToJsonElement(json.ifBlank { "{}" }) as? JsonObject ?: JsonObject(emptyMap())
} catch (e: SerializationException) {
    JsonObject(emptyMap())
}

/** The "where" reported in a result: the foreground App on the phone, the site on the web (what is reported in the action's own screen also counts); null if neither is reported. */
internal fun placeOf(content: JsonObject): Place? {
    val screen = content["screen"] as? JsonObject
    fun f(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
    (f(content, "currentApp") ?: f(screen, "currentApp"))?.let { return Place.app(it) }
    return (f(content, "currentSite") ?: f(screen, "currentSite"))?.let(Place::site)
}

/** Actions whose result carries a site (the currentSite of a screen read, and the URLs from opening a web page and reading a page). */
private val SITE_RESULT_VERBS = setOf(Verb.Observe, Verb.ListElements, Verb.Navigate, Verb.ReadPage)

/**
 * Where the task is after this call; null if the result does not say (keep the earlier one). "Where" is a phone App or a website: switching to the web or to another site both count as a change of place.
 * The result of opening or reading a web page carries only a URL: which site it reached is worked out from the URL's host (the same algorithm as the currentSite reported by a screen read).
 */
internal fun placeAfter(verb: Verb?, content: JsonObject): Place? =
    placeOf(content) ?: if (verb in SITE_RESULT_VERBS && content["ok"] == JsonPrimitive(true))
        (content["url"] as? JsonPrimitive)?.contentOrNull?.let(UrlHost::of)?.let(Place::site) else null
