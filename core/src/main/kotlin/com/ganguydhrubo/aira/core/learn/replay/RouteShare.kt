package com.ganguydhrubo.aira.core.learn.replay

import com.ganguydhrubo.aira.core.tool.ToolIndex
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

/**
 * A shared route: the local route as it is ([route]), plus a name and description for people.
 * The route format itself carries no personal data (see [RouteAnchors]: input boxes store only the hint, the variable parts of the exact words are parameterised into slots,
 * anchors exclude digits and amounts), and before sharing the UI shows the whole content to the user to confirm; on import it first goes through [RouteShareLint],
 * and whatever can be rejected at import time (unknown or non-replayable tools, fingerprint mismatch, over the limits) is rejected then, not left until run time.
 */
@Serializable
data class RouteShare(
    /** The version of the share format; import accepts only versions it knows. */
    val schema: Int = SCHEMA,
    val route: Route,
    val title: String,
    val summary: String = "",
    /** The path fingerprint computed by [RouteFingerprint]: the publisher uses it to de-duplicate (no need to upload again if someone already shared it), and the importer checks the content was not altered. */
    val fingerprint: String,
) {
    init {
        require(schema == SCHEMA) { "unsupported route share schema: $schema" }
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val SCHEMA = 1
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun of(route: Route, title: String, summary: String = "") =
            RouteShare(route = route, title = title, summary = summary, fingerprint = RouteFingerprint.of(route))

        fun decode(s: String): RouteShare = json.decodeFromString(serializer(), s)
    }
}

/**
 * Path fingerprint: a hashed version of the [samePath] semantics - each step's tool, arguments, target, plus the template, the number of slots and the apps involved.
 * Anchors do not go into the fingerprint (they differ slightly on every screen read, which does not count as different; consistent with the trade-off in [samePath]), so the same route
 * recorded on different devices and different systems has the same fingerprint, and the publisher de-duplicates by it. The encoding writes each field out explicitly and does not depend on a data class's toString,
 * which keeps it stable across versions.
 */
object RouteFingerprint {
    fun of(r: Route): String {
        val d = MessageDigest.getInstance("SHA-256")
        fun line(vararg parts: String) {
            d.update(parts.joinToString("\u0000").toByteArray())
            d.update(LINE)
        }
        line(*r.packages.sorted().toTypedArray())
        line(r.template, r.slots.toString())
        r.steps.forEach { s -> line(s.tool, s.argsJson, s.target?.encoded().orEmpty()) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private fun Selector.encoded(): String =
        listOf(role, name, resourceId.orEmpty(), bounds.joinToString(","), ordinal.toString(), uniqueAtRecord.toString())
            .joinToString("\u0000")

    private val LINE = byteArrayOf(0x0a)
}

/**
 * Import validation: structural hard constraints are rejected here; soft ones (anchors not matching because the UI changed) are handled by the run-time mismatch fallback
 * and the version evolution of "update when someone got it to work", and are not stopped here. An empty list of problems returned means it can be accepted.
 */
object RouteShareLint {
    fun check(share: RouteShare, tools: ToolIndex): List<String> {
        val problems = mutableListOf<String>()
        val r = share.route
        if (share.title.isBlank()) problems += "title is blank"
        if (r.template.isBlank()) problems += "template is blank"
        if (r.slots < 0) problems += "negative slot count"
        if (r.disabled) problems += "route is disabled"
        if (r.steps.size > MAX_ROUTE_STEPS) problems += "too many steps: ${r.steps.size} > $MAX_ROUTE_STEPS"
        if (share.encode().toByteArray(Charsets.UTF_8).size > MAX_ROUTE_BYTES) problems += "share exceeds $MAX_ROUTE_BYTES bytes"
        if (RouteFingerprint.of(r) != share.fingerprint) problems += "fingerprint does not match content"
        r.steps.forEachIndexed { i, s ->
            val info = tools[s.tool]
            when {
                info == null -> problems += "step ${i + 1}: unknown tool ${s.tool}"
                !info.routable -> problems += "step ${i + 1}: ${s.tool} is not a replayable action"
            }
            if (jsonObject(s.argsJson) == null) problems += "step ${i + 1}: args are not a JSON object"
        }
        return problems
    }

    /**
     * The apps the route will actually touch (package names recorded in the anchors): when auditing "is it really the declared task", the apps written in the declaration
     * must cover them, and a step that goes to an app outside the declaration should be stopped. The package names of the screens both before and after each step's action count (same as the part of [Route.packages] that takes the anchor package names
     * when recording the route): when a tap jumps into another app, that app only appears in this step's after (there is no next step's before after the last step).
     */
    fun touchedPackages(share: RouteShare): Set<String> =
        share.route.steps.flatMap { listOfNotNull(it.before.packageName, it.after.packageName) }.toSet()

    private val json = Json { ignoreUnknownKeys = true }

    private fun jsonObject(s: String): JsonObject? = try {
        Json.parseToJsonElement(s.ifBlank { "{}" }) as? JsonObject
    } catch (e: SerializationException) {
        null
    }
}
