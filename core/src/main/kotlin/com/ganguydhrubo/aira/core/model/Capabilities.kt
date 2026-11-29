package com.ganguydhrubo.aira.core.model

data class Capabilities(
    val toolCalls: Boolean,
    val vision: Boolean,
    val contextTokens: Int,
    val reasoning: Boolean,
    /**
     * The accuracy of visual grounding (boxing elements on a screenshot) has been verified. For a model that has not been verified, find_visually must have other corroboration before handing over a point it boxed.
     */
    val groundingVerified: Boolean = false,
    /** How the server reuses an identical prompt beginning (saves money, faster); the adapter decides from it whether the request carries cache markers. */
    val promptCaching: PromptCaching = PromptCaching.Implicit,
    /** The per-request image limit the provider explicitly publishes; when unknown, no guessing. */
    val maxImages: Int = Int.MAX_VALUE,
    /** An optional local compression trigger point, counted in tokens of the whole request. */
    val compactionTriggerTokens: Int? = null,
    /** Trigger compression by round trips: when live tool round trips exceed keepRecent + this value they are folded (null = not by round count, only by size). */
    val compactionEveryRounds: Int? = null,
)

/**
 * [Implicit]: the server reuses an identical beginning automatically, no marking in the request. [Explicit]: the message must mark where the cache goes up to (cache_control),
 * and without marking nothing is reused. [None]: no reuse.
 */
enum class PromptCaching(val wire: String) {
    Implicit("implicit"), Explicit("explicit"), None("none");

    companion object {
        fun of(wire: String?): PromptCaching = entries.firstOrNull { it.wire == wire } ?: Implicit
    }
}

enum class ModelRole { Main, Vision, Light }
