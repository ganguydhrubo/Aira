package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ListedModel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A selectable model in the list. [capabilities] are the merged capabilities: those the API gave are used as is, and those it did not give keep the preset's initial values;
 * [toolCallsKnown] and [visionKnown] record which ones the API stated explicitly (the UI uses them to mark "unconfirmed").
 * [chat] is whether the API said it is a chat model (see [ListedModel.chat]); null if it did not say.
 * [typed] true means it is not among the listed models and was typed in by the user (the UI marks it "typed in").
 * [visionByUser] is whether the user said it can see images (see [Provider.visionOverrides]); null if not said; what was said is already counted in [capabilities].
 */
data class ModelOption(
    val id: String,
    val capabilities: Capabilities,
    val toolCallsKnown: Boolean,
    val visionKnown: Boolean,
    val contextKnown: Boolean,
    val displayName: String = "",
    val chat: Boolean? = null,
    val typed: Boolean = false,
    val visionByUser: Boolean? = null,
) {
    /** Capability flags for reference; they are not used to filter when the user picks a model. */
    val canBeMain: Boolean get() = capabilities.toolCalls
    val canSee: Boolean get() = capabilities.vision
}

object ModelOptions {
    /**
     * Merges the listed models with the preset capabilities. Those usable as the main model come first, and the rest keep the order the provider gave.
     * A model that only lists an API protocol Aira cannot speak (see [ListedModel.usable]) will always fail chat calls, so it is not listed by default;
     * when [includeUnsupported] is true it is listed too (provider details and voice models need the full catalogue).
     */
    fun merge(listed: List<ListedModel>, base: Capabilities, includeUnsupported: Boolean = false): List<ModelOption> =
        listed.filter { includeUnsupported || it.usable }.map { m ->
            ModelOption(
                id = m.id,
                capabilities = base.copy(
                    toolCalls = m.toolCalls ?: base.toolCalls,
                    vision = m.vision ?: base.vision,
                    contextTokens = m.contextTokens ?: base.contextTokens,
                    reasoning = m.reasoning ?: base.reasoning,
                    // How accurately it locates things when looking at images counts only after real testing, so every newly connected model is unverified
                    groundingVerified = false,
                ),
                toolCallsKnown = m.toolCalls != null,
                visionKnown = m.vision != null,
                contextKnown = m.contextTokens != null,
                displayName = m.displayName,
                chat = m.chat,
            )
        }.sortedBy { if (it.canBeMain) 0 else 1 }

    /**
     * The order for picking a main model and trying calls: only models usable as main and not looking like another purpose (see [looksNonChat]);
     * first the provider's own (the model name or display name contains a word in [familyTokens], see [ProviderPreset.familyTokens]),
     * then those the API explicitly says can call tools; within the provider's own tier, newer versions in the model name come first (see [ModelVersion]:
     * for the same version the stable release comes first, and those with no readable version go after those with one), the rest in list order.
     * A provider's list is often oldest model first, and old models may already be offline; other providers' models each have their own version numbers and are not compared together.
     */
    fun candidates(options: List<ModelOption>, familyTokens: List<String> = emptyList()): List<String> =
        options.filter { it.canBeMain && !looksNonChat(it) }
            .map { Triple(it, inFamily(it, familyTokens), ModelVersion.of(it.id)) }
            .sortedWith(
                compareBy<Triple<ModelOption, Boolean, ModelVersion>>({ if (it.second) 0 else 1 }, { if (it.first.toolCallsKnown) 0 else 1 })
                    .thenComparator { a, b -> if (a.second) ModelVersion.NEWEST_FIRST.compare(a.third, b.third) else 0 },
            )
            .map { it.first.id }

    /** The main model chosen by default: the first of [candidates]; if there are none, the first one usable as the main model. */
    fun defaultMain(options: List<ModelOption>, familyTokens: List<String> = emptyList()): String? =
        candidates(options, familyTokens).firstOrNull() ?: options.firstOrNull { it.canBeMain }?.id

    /** The provider's own model words for the preset whose address matches; empty if the address is not recognised. */
    fun familyOf(baseUrl: String): List<String> = ProviderPresets.forBaseUrl(baseUrl.trim())?.familyTokens.orEmpty()

    private fun inFamily(o: ModelOption, tokens: List<String>): Boolean =
        tokens.any { t -> o.id.contains(t, ignoreCase = true) || o.displayName.contains(t, ignoreCase = true) }

    /**
     * Looks like it is not a chat model (embedding, rerank, speech, image drawing, moderation...): if the API said so, follow the API; if not, split the model name at punctuation and slashes,
     * and if any segment starts with a word in [NON_CHAT_WORDS] it counts.
     */
    fun looksNonChat(o: ModelOption): Boolean =
        o.chat?.not() ?: o.id.lowercase().split(Regex("[^a-z0-9]+")).any { part -> NON_CHAT_WORDS.any { part.startsWith(it) } }

    private val NON_CHAT_WORDS = listOf(
        "embed", "rerank", "tts", "whisper", "transcribe", "speech", "audio", "realtime", "image", "dall", "moderation", "ocr", "asr",
    )

    /** Short form of the context length: 64K, 1M. */
    fun contextLabel(tokens: Int): String = when {
        tokens >= 1_000_000 && tokens % 1_000_000 < 50_000 -> "${tokens / 1_000_000}M"
        tokens >= 1_000_000 -> String.format("%.1fM", tokens / 1_000_000.0)
        tokens >= 1000 -> if (tokens % 1024 == 0) "${tokens / 1024}K" else "${(tokens + 500) / 1000}K"
        else -> "$tokens"
    }

    /**
     * Whether a model counts as able to see images when doing work: what the user said about this model ([userSaid]) comes first; if nothing was said, using it for vision too ([usedForVision]:
     * choosing it as the vision model, or vision "uses the main model") counts as the user saying it can see; only if neither applies, [stored] is used (as listed explicitly, or the preset's initial value if not written).
     */
    fun seesImages(stored: Boolean, userSaid: Boolean?, usedForVision: Boolean): Boolean = userSaid ?: (usedForVision || stored)

    /** A provider's initial capabilities: the preset's if the address matches a preset, otherwise those of "custom". */
    fun baseOf(p: Provider): Capabilities = (ProviderPresets.forBaseUrl(p.baseUrl) ?: ProviderPresets.custom).capabilities

    /**
     * All models selectable for a provider: the remembered list (merged with initial capabilities; for those already configured, the capabilities in the configuration),
     * plus models that are configured but not in the list (for example typed in manually), and those typed in before but not yet configured ([Provider.typedModels]).
     * When [includeTts] is true, it also lists models in the list that state an API protocol Aira cannot speak (provider details need the full catalogue).
     * For those where the user said whether they can see images ([Provider.visionOverrides]), what the user said applies.
     */
    fun ofProvider(p: Provider, configs: List<ProviderConfig>, includeTts: Boolean = false): List<ModelOption> =
        listedOf(p, configs, includeTts).mapNotNull { o ->
            val said = p.visionOverrides[o.id] ?: return@mapNotNull o
            o.copy(capabilities = o.capabilities.copy(vision = said), visionByUser = said)
        }

    private fun listedOf(p: Provider, configs: List<ProviderConfig>, includeTts: Boolean): List<ModelOption> {
        val saved = configs.filter { it.providerId == p.id }
        val byModel = saved.associateBy { it.model }
        val base = baseOf(p)
        val listed = merge(p.models.orEmpty(), base, includeUnsupported = includeTts).map { o -> byModel[o.id]?.let { o.copy(capabilities = it.capabilities) } ?: o }
        val rest = saved.filter { c -> listed.none { it.id == c.model } }.map {
            // For a provider whose models cannot be listed, all models are typed in; for one that has a list, a model that later dropped out of the list does not count as typed in
            val typed = it.model in p.typedModels || p.models?.isEmpty() == true
            ModelOption(it.model, it.capabilities, toolCallsKnown = false, visionKnown = false, contextKnown = false, typed = typed)
        }
        val options = listed + rest
        val knownIds = options.mapTo(mutableSetOf()) { it.id }
        // Typed in before and not yet used for any purpose (no configuration): still listed, with capabilities from this provider's initial values
        val typed = p.typedModels.filter { it !in knownIds }.sorted().map {
            ModelOption(it, base, toolCallsKnown = false, visionKnown = false, contextKnown = false, typed = true)
        }
        return options + typed
    }
}

/**
 * The version read from a model name, used only to order models of the same provider, without judging which tier (flash, pro, lite...) is better.
 * The model name is cut into segments at `-` `_` `:` `/` and so on (lowercase, keeping decimal points):
 * - [numbers] is the first segment that looks like a version number: 1-2 digits, optionally with a decimal (`2.5`, `3.1`), optionally with letters before (`qwen3`, `v3.2`, `k2`, `x4`),
 *   and optionally one letter after (`4o`, `1v`); ones ending in b / k / m are parameter counts or context lengths (`72b`, `8k`) and do not count.
 *   A following pure 1-2 digit segment is joined as a minor version (`claude-3-5` -> 3.5, `seed-1-6` -> 1.6).
 * - [date] is the date or snapshot number made from the remaining pure-digit segments: with a 4-digit year, read as year-month-day (`-2025-08-07`, `-09-2025`),
 *   otherwise the number as written (`-0827`, `-20241022`, `-001`; a 6-digit one is treated as a date with a two-digit year); null if there is none.
 * - [stage]: 0 stable release; 1 aliases that change, such as `latest`; 2 preview, experimental (`preview`, `exp`, `beta`, `alpha`, `rc`...).
 * If there is neither a version number nor a date, it cannot be read ([parsed] is false).
 */
internal data class ModelVersion(val numbers: List<Int>, val stage: Int, val date: Long?) {
    val parsed: Boolean get() = numbers.isNotEmpty() || date != null

    companion object {
        /** Readable ones first; larger versions first; for the same version, stable, alias, preview in that order; those with no date (mostly pointing at the latest snapshot) first, then newer dates first. */
        val NEWEST_FIRST: Comparator<ModelVersion> = Comparator { a, b ->
            when {
                a.parsed != b.parsed -> if (a.parsed) -1 else 1
                !a.parsed -> 0
                else -> compareNumbers(b.numbers, a.numbers).takeIf { it != 0 }
                    ?: a.stage.compareTo(b.stage).takeIf { it != 0 }
                    ?: compareValues(b.date ?: Long.MAX_VALUE, a.date ?: Long.MAX_VALUE)
            }
        }

        fun of(id: String): ModelVersion {
            val parts = id.lowercase().split(Regex("[^a-z0-9.]+")).filter { it.isNotEmpty() }
            var numbers = emptyList<Int>()
            var at = -1
            for ((i, p) in parts.withIndex()) {
                val m = VERSION.matchEntire(p) ?: continue
                if (m.groupValues[3] in SIZE_SUFFIXES) continue
                numbers = m.groupValues[2].split('.').map { it.toInt() }
                at = i
                break
            }
            var end = at + 1
            if (at >= 0 && numbers.size == 1) {
                // Minor version separated by a hyphen: claude-3-5, seed-1-6
                while (end < parts.size && numbers.size < 3 && MINOR.matches(parts[end])) numbers = numbers + parts[end++].toInt()
            }
            val rest = parts.filterIndexed { i, _ -> i < at || i >= end }
            val stage = when {
                rest.any { p -> PRE_RELEASE.any { p.startsWith(it) } } -> 2
                "latest" in rest -> 1
                else -> 0
            }
            return ModelVersion(numbers, stage, dateOf(rest.filter { p -> p.all { it.isDigit() } }))
        }

        private fun dateOf(digits: List<String>): Long? {
            if (digits.isEmpty()) return null
            val year = digits.firstOrNull { it.length == 4 && it.toInt() in 1990..2099 }
            if (year != null) {
                val md = (digits - year).take(2).map { it.take(2).toLong() }
                return year.toLong() * 10_000 + (md.getOrNull(0) ?: 0) * 100 + (md.getOrNull(1) ?: 0)
            }
            val joined = digits.joinToString("").take(14)
            return if (digits.size == 1 && joined.length == 6) 20_000_000 + joined.toLong() else joined.toLong()
        }

        private fun compareNumbers(a: List<Int>, b: List<Int>): Int {
            for (i in 0 until maxOf(a.size, b.size)) {
                val c = (a.getOrNull(i) ?: 0).compareTo(b.getOrNull(i) ?: 0)
                if (c != 0) return c
            }
            return 0
        }

        private val VERSION = Regex("([a-z]*)((?:0|[1-9]\\d?)(?:\\.\\d{1,3})*)([a-z]?)")
        private val MINOR = Regex("[1-9]?\\d")
        private val SIZE_SUFFIXES = setOf("b", "k", "m")
        private val PRE_RELEASE = listOf("preview", "exp", "beta", "alpha", "rc", "dev", "test")
    }
}

/** A provider's grouping rule and display name: the same API type, the same address and the same name count as the same provider. */
object ProviderConnection {
    fun keyOf(kind: ProviderConfig.Kind, baseUrl: String, name: String) = "${kind.name}|${normalizeUrl(baseUrl)}|${name.trim()}"

    /** If no name was given, the address's host name is used. */
    fun displayName(c: ProviderConfig): String = c.name.ifBlank { nameForUrl(c.baseUrl) }

    fun nameForUrl(baseUrl: String): String =
        ProviderPresets.forBaseUrl(baseUrl)?.label ?: baseUrl.trim().toHttpUrlOrNull()?.host ?: baseUrl.trim()

    fun normalizeUrl(url: String) = url.trim().trimEnd('/')
}
