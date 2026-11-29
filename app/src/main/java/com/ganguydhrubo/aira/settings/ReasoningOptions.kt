package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.proactive.ProactiveCall
import com.ganguydhrubo.aira.core.model.ListedModel

/**
 * Reasoning levels. For models whose levels the provider list states, all four protocols (Chat Completions, Messages, generateContent, Responses) follow it
 * (the Anthropic list states each model's supported levels and reasoning modes item by item, see ModelCatalog; for OpenAI-compatible protocols the `none` stated in the official docs is added, see [withDocumentedOff]);
 * when not stated: the Responses family gets generic manual levels, and OpenAI-compatible protocols first get the levels stated in the preset's official docs (see [ProviderPreset.reasoningLevels]),
 * and third-party gateways that match no preset also get generic manual levels - both carry a note that actual support depends on the server and by default no field is sent; other protocols are not guessed:
 * each model recognises different levels and spellings, and a wrong guess gets every request rejected.
 */
data class ReasoningOptions(val levels: List<String>, val fromProvider: Boolean) {
    companion object {
        // When the list does not state levels, offered for manual choice without claiming every model supports them; the UI explains, and by default none is ever specified.
        private val manualLevels = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

        fun of(config: ProviderConfig, listed: ListedModel?): ReasoningOptions? {
            listed?.reasoningEfforts?.let { declared ->
                // The plan API's model catalogue once listed as selectable an ultra that the server does not accept. The catalogue is external input too:
                // this integration shows only the levels the request layer really knows, so bad metadata cannot turn every call into an HTTP 400.
                val levels = if (config.kind == ProviderConfig.Kind.ChatGpt) declared.filter(manualLevels::contains) else declared
                return ReasoningOptions(withDocumentedOff(config, listed, levels), fromProvider = true)
            }
            // Still returns empty options, so an old saved level can go back to default in the UI.
            if (listed?.reasoning == false) return ReasoningOptions(emptyList(), fromProvider = true)
            return when (ProviderStore.adapterFor(config, listed?.endpoint).first) {
                ProviderConfig.Kind.OpenAiResponses, ProviderConfig.Kind.ChatGpt, ProviderConfig.Kind.Xai ->
                    ReasoningOptions(manualLevels, fromProvider = false)
                // As many levels as the preset's official docs state for this provider; for OpenAI-compatible addresses that match no preset (third-party gateways)
                // the generic levels are given too and marked "source is not the provider", so the entry can render and the user explicitly takes the risk; the default is still "Default" with no field sent.
                ProviderConfig.Kind.OpenAiCompat ->
                    ProviderPresets.forBaseUrl(config.baseUrl)?.reasoningLevels
                        ?.takeIf { it.isNotEmpty() }?.let { ReasoningOptions(it, fromProvider = false) }
                        ?: ReasoningOptions(manualLevels, fromProvider = false)
                ProviderConfig.Kind.Anthropic, ProviderConfig.Kind.Gemini -> null
            }
        }

        /**
         * The list states the strengths selectable when reasoning is on (DeepSeek's `effort.supported_levels` is low / high / max),
         * and the official docs also state `none` to turn reasoning off, which is added at the front, so that reading the list does not leave reasoning impossible to turn off. Only the `none` stated in the preset is added, no other levels.
         */
        private fun withDocumentedOff(config: ProviderConfig, listed: ListedModel, levels: List<String>): List<String> {
            if (levels.isEmpty() || OFF in levels) return levels
            // Computed by the API this model actually uses: not added when the list states another protocol for it
            if (ProviderStore.adapterFor(config, listed.endpoint).first != ProviderConfig.Kind.OpenAiCompat) return levels
            val documented = ProviderPresets.forBaseUrl(config.baseUrl)?.reasoningLevels.orEmpty()
            return if (OFF in documented) listOf(OFF) + levels else levels
        }

        private const val OFF = "none"
    }
}

/**
 * Reply limit and reasoning level when building a model for proactive features (cheap background calls).
 *
 * Level: only when the provider list states this model's levels ([ReasoningOptions.fromProvider]), take the lowest of them (ordered by [RANK],
 * since the list itself may be unsorted; unrecognised levels are not taken); where the list does not state them (manual levels, preset levels) no guess is made and the level chosen for this role is used as is.
 * The reply limit is given only by the Messages and generateContent protocols (see ProviderStore.buildModel), and only for the two kinds of request with short replies
 * (judging, summarising topics, see [ProactiveCall.long]): reasoning tokens count within the limit, so when it can be determined that there is no reasoning (the level is none, or the Messages protocol has no level chosen,
 * and reasoning is off anyway) [CAP] is given, otherwise the wider [CAP_THINKING], so reasoning does not use up the limit and leave an empty reply.
 * Segment, daily, weekly and monthly summaries get no separate limit (null, as in ordinary tasks the adapter default is used): one has a dozen or so sentences of a hundred or more characters each, which several hundred tokens cannot hold,
 * and a truncated reply cannot be read, so that one could never be completed.
 */
internal object ProactiveModelSetup {
    /** Judging a batch has at most 8 items, each with one sentence of reasoning; summarising topics gives at most a dozen or so short tags. Even counting all reasons as full (one and a half tokens per character) it still fits. */
    const val CAP = 2_400
    const val CAP_THINKING = 4_096
    private val RANK = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

    /** The lowest level among those the provider states; null if none is stated, or none is recognised. */
    fun lowestDeclared(options: ReasoningOptions?): String? =
        options?.takeIf { it.fromProvider }?.levels?.filter { it in RANK }?.minByOrNull(RANK::indexOf)

    /** The level and reply limit actually used (null means no separate limit). [adapter] is the protocol actually used, [roleEffort] is the level chosen for this role, and [call] is which kind of request. */
    fun of(adapter: ProviderConfig.Kind, options: ReasoningOptions?, roleEffort: String?, call: ProactiveCall): Pair<String?, Int?> {
        val effort = lowestDeclared(options) ?: roleEffort
        val noThinking = effort == "none" || (adapter == ProviderConfig.Kind.Anthropic && effort == null)
        return effort to when {
            call.long -> null
            noThinking -> CAP
            else -> CAP_THINKING
        }
    }
}
