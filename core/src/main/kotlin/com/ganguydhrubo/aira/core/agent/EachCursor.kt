package com.ganguydhrubo.aira.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Q1+Q2 prototype: the stable key of "locate an item + find the next one, skip those done" in a `do_each` loop, and "scroll to find more".
 *
 * Findings (Q1 verified, Q2 continuing):
 * - `ref` is reshuffled on every screen read, so it cannot recognise "the same item" across snapshots;
 * - `resourceId` exists in a real a11y tree, but list items are homogeneous (the same widget type and identical resourceId), so it cannot tell item 1 from item 2;
 * - the identity that is stable across snapshots and across scrolls is `contentKey = role|name` (the content);
 * - items with the same name are told apart by `ordinal` (the sequence number of same names in this snapshot) **within one screen**, but ordinal depends on position, goes stale after scrolling, and cannot be used across screens.
 *
 * This is an unwired prototype, only to verify the stable key and the scrolling scheme; it will be tidied up when `do_each` is formally implemented.
 */
internal class EachCursor {

    /** One matched item: the element visible to the model + locating information. */
    data class Item(
        val contentKey: String, // role|name -- an identity stable across snapshots and scrolls
        val ordinal: Int,       // the sequence number of same-named items in this snapshot (0,1,...), used only to tell same names apart within this snapshot, not across screens
        val role: String,
        val name: String,
        val ref: String,        // the ref used for tapping this round (the actionRef of the tappable ancestor, or its own ref if none; valid within this snapshot)
    )

    /** Match [elements] by pattern (role? / text?), and work out contentKey and ordinal for each. */
    fun match(elements: List<JsonObject>, role: String?, text: String?): List<Item> {
        val count = mutableMapOf<String, Int>()
        val out = mutableListOf<Item>()
        for (e in elements) {
            val r = (e["role"] as? JsonPrimitive)?.contentOrNull ?: ""
            val n = (e["name"] as? JsonPrimitive)?.contentOrNull ?: ""
            // The tap must land on the tappable ancestor: in a find result actionRef is the tappable ancestor and ref is the matched node itself.
            val ref = (e["actionRef"] as? JsonPrimitive)?.contentOrNull
                ?: (e["ref"] as? JsonPrimitive)?.contentOrNull ?: ""
            val roleOk = role == null || r == role
            val textOk = text == null || n.contains(text)
            if (!roleOk || !textOk) continue
            val ck = "$r|$n"
            val o = count.getOrDefault(ck, 0)
            count[ck] = o + 1
            out += Item(ck, o, r, n, ref)
        }
        return out
    }
}

/**
 * Q2 prototype: a scroll cursor -- across many screen reads and scrolls, do each contentKey exactly once, and stop when scrolled to the bottom.
 *
 * Usage (the caller drives scrolling, and the cursor only decides):
 * ```
 * var justScrolled = false
 * while (true) {
 *     val elements = readScreen()
 *     when (val s = cursor.advance(elements, justScrolled)) {
 *         is DoNext -> { doItem(s.item); cursor.finish(s.item); justScrolled = false }
 *         Scroll    -> { scrollDown(); justScrolled = true }
 *         End       -> break
 *     }
 * }
 * ```
 *
 * Stop condition: just scrolled once, and this screen read showed no new contentKey (the bottom was reached).
 * Known boundary: items with the same name (the same contentKey) converge to "do once" -- the element's own information is not enough to tell two same-named items apart across scrolls,
 * and the real fix is finer item matching (making contentKey unique), not the key.
 */
internal class ScrollCursor(
    private val role: String?,
    private val text: String?,
) {
    private val each = EachCursor()
    val seen = mutableSetOf<String>()   // contentKeys seen (across scrolls)
    val done = mutableSetOf<String>()   // contentKeys already handled

    sealed class Step {
        data class DoNext(val item: EachCursor.Item) : Step()
        object Scroll : Step()
        object End : Step()
    }

    /** Given the [elements] read on the current screen and whether it just scrolled [justScrolled], returns the next step. */
    fun advance(elements: List<JsonObject>, justScrolled: Boolean): Step {
        val items = each.match(elements, role, text)
        val newContent = items.filter { it.contentKey !in seen }.map { it.contentKey }
        seen += items.map { it.contentKey }
        val next = items.firstOrNull { it.contentKey !in done }
        if (next != null) return Step.DoNext(next)
        return if (justScrolled && newContent.isEmpty()) Step.End else Step.Scroll
    }

    /** After handling [item], mark its contentKey as done. */
    fun finish(item: EachCursor.Item) {
        done += item.contentKey
    }
}
