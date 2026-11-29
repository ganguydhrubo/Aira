package com.ganguydhrubo.aira.core.safety.guard

import com.ganguydhrubo.aira.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Reading the screen, looking at the image, diagnosing the screen and the like: the guard counts repeats per tool, not per arguments. */
internal val DIAGNOSTIC_VERBS = setOf(Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.Describe, Verb.Diagnose, Verb.ViewPastScreens)
/** Read-only page-viewing tools: reading repeatedly with them while the page has not changed is handled by [OperationGuards.read]. */
internal val PAGE_READ_VERBS = DIAGNOSTIC_VERBS + setOf(Verb.ReadPage, Verb.EvaluateJs, Verb.SiteCommand)

/** Fingerprint of a tool result (without the screen-read numbering that changes every time). */
internal fun resultFingerprint(content: JsonObject): Long {
    val text = JsonObject(content - "snapshotId" - "guard" - "advice").toString()
    var h = -0x340d631b7bdddcdbL
    for (b in text.toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
    return h
}

/** Screen fingerprint: 64-bit FNV-1a of the element list text. A text-only model has no screenshot, yet can still tell that the screen has not changed. */
internal fun elementsHash(elements: JsonArray?): Long? {
    elements ?: return null
    // Without the numbering: with stable numbering on, repeated elements with the same name on one screen get new numbers on every read, which must not count as a different screen
    val text = JsonArray(elements.map { e -> (e as? JsonObject)?.let { JsonObject(it - "ref") } ?: e }).toString()
    var h = -0x340d631b7bdddcdbL
    for (b in text.toByteArray(Charsets.UTF_8)) {
        h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
    }
    return h
}
