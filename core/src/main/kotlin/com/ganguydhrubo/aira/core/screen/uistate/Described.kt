package com.ganguydhrubo.aira.core.screen.uistate

import kotlin.math.hypot

/**
 * Point at an element by description without a ref: [text] is the text it shows or its accessibility name (when typing it may also be the input field's hint), [role] is optional,
 * and when [field] is true only input fields are looked for (for typing).
 */
data class ElementQuery(val text: String, val role: String? = null, val field: Boolean = false)

sealed interface DescribedMatch {
    /** [exact]: the name (or hint) is identical to the description; otherwise it was found by prefix or containment, and the result must say who was actually matched. */
    data class Found(val element: UiElement, val exact: Boolean) : DescribedMatch
    /** More than one matches; [candidates] with the operable ones first, the rest in read order. */
    data class Ambiguous(val candidates: List<UiElement>) : DescribedMatch
    data object None : DescribedMatch
}

/**
 * Find the single element by description in one screen. Whitespace is removed and case ignored before comparing. Searched in layers from strict to loose, using the first layer that has a result:
 * name (or hint) identical -> name starts with the description -> name contains the description (this layer accepts only operable elements, so a passage of body text that happens to contain these words does not match).
 * Within one layer the operable ones (for typing, whether it can take input; otherwise whether it can be tapped; disabled ones do not count) come first: exactly one is the answer;
 * several, or none operable but several matching, is [DescribedMatch.Ambiguous], no guessing. When [role] is given only that role is looked at.
 */
object DescribedTarget {
    fun match(elements: List<UiElement>, q: ElementQuery): DescribedMatch {
        val want = norm(q.text)
        if (want.isEmpty()) return DescribedMatch.None
        val pool = elements.filter { e ->
            (!q.field || e.editable) && (q.role == null || e.role.equals(q.role.trim(), ignoreCase = true))
        }
        val tiers: List<Pair<(String) -> Boolean, Boolean>> = listOf(
            { s: String -> s == want } to false, { s: String -> s.startsWith(want) } to false, { s: String -> want in s } to true,
        )
        for ((i, tier) in tiers.withIndex()) {
            val (test, actionableOnly) = tier
            val hits = pool.filter { e -> labels(e, q.field).any(test) && (!actionableOnly || usable(e, q.field)) }
            if (hits.isEmpty()) continue
            val usable = hits.filter { usable(it, q.field) }
            return when {
                usable.size == 1 -> DescribedMatch.Found(usable[0], exact = i == 0)
                usable.isEmpty() && hits.size == 1 -> DescribedMatch.Found(hits[0], exact = i == 0)
                else -> DescribedMatch.Ambiguous(usable + (hits - usable.toSet()))
            }
        }
        return DescribedMatch.None
    }

    /** Operable: for typing whether it can take input, otherwise whether it can be tapped or take input; ones the page marked disabled do not count. */
    fun usable(e: UiElement, field: Boolean): Boolean =
        UiStates.DISABLED !in e.states && (if (field) e.editable else e.clickable || e.editable)

    /** The nearest other piece of named text to [e] (with a different name): when candidates share a name, it tells which one is which. */
    fun neighbour(e: UiElement, elements: List<UiElement>): String? = elements
        .filter { it !== e && it.name.isNotBlank() && norm(it.name) != norm(e.name) }
        .minByOrNull { hypot((it.centerX - e.centerX).toDouble(), (it.centerY - e.centerY).toDouble()) }?.name

    /** The text an element can be described by: its name; an input field also has its own hint. */
    private fun labels(e: UiElement, field: Boolean): List<String> =
        listOfNotNull(e.name, e.placeholder.takeIf { field || e.editable }).map(::norm).filter { it.isNotEmpty() }

    private fun norm(s: String) = s.filterNot(Char::isWhitespace).lowercase()
}
