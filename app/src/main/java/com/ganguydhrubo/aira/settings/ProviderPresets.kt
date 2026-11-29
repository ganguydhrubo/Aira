package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.PromptCaching
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Common provider templates when adding a model: they only pre-fill the API type, base URL and the initial ticks of capabilities,
 * the model name and key are filled in by the user, and capabilities can also be changed.
 * [sessionHeader] is the request header name where the provider requires the conversation session number (see [com.ganguydhrubo.aira.core.model.ModelSession]); null if not needed.
 * [selfHosted] is a service running on the user's own machine: [baseUrl] is only the default port on this device, the form lets the user change it to that machine's address, and the key may be left empty.
 * [familyTokens] are words (lowercase) that all of this provider's own model names contain: when the key lists models from other providers too, the provider's own are tried first by default (see [ModelOptions.candidates]);
 * none for providers that host many providers' models or that run on your own machine.
 */
data class ProviderPreset(
    val label: String,
    val kind: ProviderConfig.Kind,
    val baseUrl: String,
    val capabilities: Capabilities,
    val sessionHeader: String? = null,
    val selfHosted: Boolean = false,
    val familyTokens: List<String> = emptyList(),
    /**
     * The reasoning levels stated in this provider's official docs: when the list API does not return levels (as with most OpenAI-compatible protocols), the UI offers these levels.
     * Fill in only values confirmed by the official docs, no guessing; in the order the provider states.
     */
    val reasoningLevels: List<String> = emptyList(),
    /** The address contains a parameter the user must replace (such as {account_id}) or the provider requires a personalised endpoint: the UI allows editing the address. */
    val urlEditable: Boolean = false,
)

object ProviderPresets {
    private fun caps(vision: Boolean = false, context: Int = 64_000, caching: PromptCaching = PromptCaching.Implicit) =
        Capabilities(toolCalls = true, vision = vision, contextTokens = context, reasoning = false, promptCaching = caching)

    /** The template whose Base URL matches (when another template was chosen at add time, or an address is given directly in a test, the initial capabilities are filled in by address); null if none. */
    fun forBaseUrl(url: String): ProviderPreset? = all.firstOrNull { preset ->
        preset.baseUrl.isNotEmpty() && (
            url.trimEnd('/') == preset.baseUrl.trimEnd('/') ||
            (preset.baseUrl.contains('{') && matchesTemplate(preset.baseUrl, url))
        )
    }

    private fun matchesTemplate(template: String, url: String): Boolean {
        val parts = template.split("{account_id}")
        if (parts.size != 2) return false
        val prefix = parts[0]
        val suffix = parts[1].trimEnd('/')
        val trimmed = url.trim().trimEnd('/')
        if (!trimmed.startsWith(prefix) || !trimmed.endsWith(suffix)) return false
        val middle = trimmed.substring(prefix.length, trimmed.length - suffix.length)
        return middle.isNotEmpty() && !middle.contains('/')
    }

    /**
     * Which provider template's address has the same host name (the path may differ): when a custom entry uses some provider's official address, suggest switching to that template.
     * Self-run services (local addresses) do not count. Null if the address is not recognised or nothing matches.
     */
    fun forHost(url: String): ProviderPreset? {
        val host = url.trim().toHttpUrlOrNull()?.host ?: return null
        // Zhipu's standard API and Coding Plan share a host but differ in path; the preset with more path in common is the more specific one.
        return all.filter { !it.selfHosted && it.baseUrl.isNotEmpty() && it.baseUrl.toHttpUrlOrNull()?.host == host }
            .maxByOrNull { pathOverlap(it.baseUrl, url) }
    }

    val all: List<ProviderPreset> = listOf(
        // The official API uses Responses: the new flagship models must call tools through Responses, and Chat Completions with tools is rejected. Listing models is likewise GET /models
        ProviderPreset("OpenAI", ProviderConfig.Kind.OpenAiResponses, "https://api.openai.com/v1", caps(vision = true, context = 400_000), familyTokens = listOf("gpt")),
        ProviderPreset("Anthropic", ProviderConfig.Kind.Anthropic, "https://api.anthropic.com", caps(vision = true, context = 200_000), familyTokens = listOf("claude")),
        ProviderPreset("Gemini", ProviderConfig.Kind.Gemini, "https://generativelanguage.googleapis.com", caps(vision = true, context = 128_000), familyTokens = listOf("gemini")),
        ProviderPreset("xAI", ProviderConfig.Kind.OpenAiCompat, "https://api.x.ai/v1", caps(vision = true, context = 256_000), familyTokens = listOf("grok")),
        ProviderPreset("Groq", ProviderConfig.Kind.OpenAiCompat, "https://api.groq.com/openai/v1", caps(context = 128_000)),
        // The model-listing API states for each model whether it can call tools, see images, and its context length
        ProviderPreset("Mistral", ProviderConfig.Kind.OpenAiCompat, "https://api.mistral.ai/v1", caps(vision = true, context = 128_000), familyTokens = listOf("mistral")),
        ProviderPreset("OpenRouter", ProviderConfig.Kind.OpenAiCompat, "https://openrouter.ai/api/v1", caps()),
        // Cloudflare Workers AI: OpenAI-compatible endpoint; the {account_id} in the address must be replaced with the user's Cloudflare account ID
        ProviderPreset("Cloudflare Workers AI", ProviderConfig.Kind.OpenAiCompat, "https://api.cloudflare.com/client/v4/accounts/{account_id}/ai/v1", caps(vision = true, context = 128_000), familyTokens = listOf("llama-3.3", "gpt-oss", "llama-4", "llama", "gemma", "mistral"), urlEditable = true),
        // Subscription based, one key for many providers' models; which protocol and which address each model uses is stated one by one in the model list, and the API type here is only the fallback when not stated.
        // Every request must carry the conversation's session number, or it is rejected (HTTP 400)
        ProviderPreset("OpenCode Go", ProviderConfig.Kind.OpenAiCompat, "https://opencode.ai/zen/go/v1", caps(), sessionHeader = "x-opencode-session"),
        ProviderPreset("OpenDesign Go", ProviderConfig.Kind.OpenAiCompat, "https://amr-link.open-design.ai/v1", caps()),
        // Runs on your own machine: the address is the default port on this device; when it runs on a computer, change it to the computer's LAN address; no key needed
        ProviderPreset("Ollama", ProviderConfig.Kind.OpenAiCompat, "http://127.0.0.1:11434/v1", caps(), selfHosted = true),
        ProviderPreset("LM Studio", ProviderConfig.Kind.OpenAiCompat, "http://127.0.0.1:1234/v1", caps(), selfHosted = true),
        // From V4 both models (deepseek-flash / deepseek-v4-pro) have a 1M context: when the window is still at the old default 64k,
        // compression frequently rewrites the request prefix, the provider's prefix cache is invalidated as a whole, and the cost of the same task can differ several times over
        // Reasoning levels follow the official docs (create-chat-completion): the possible values of reasoning_effort are none/low/high/max,
        // none turns reasoning off and the others turn it on; when omitted, the server default is thinking on. minimal/medium/xhigh are not listed: the docs say they are only aliases
        ProviderPreset("DeepSeek", ProviderConfig.Kind.OpenAiCompat, "https://api.deepseek.com", caps(context = 1_000_000),
            familyTokens = listOf("deepseek"), reasoningLevels = listOf("none", "low", "high", "max")),
        // On this provider's OpenAI-compatible API, many models (such as the qwen3.5 series) have only explicit caching: if not marked, it is never reused
        ProviderPreset("Qwen (Alibaba Cloud)", ProviderConfig.Kind.OpenAiCompat, "https://dashscope.aliyuncs.com/compatible-mode/v1", caps(caching = PromptCaching.Explicit), familyTokens = listOf("qwen")),
        ProviderPreset("Kimi", ProviderConfig.Kind.OpenAiCompat, "https://api.moonshot.cn/v1", caps(), familyTokens = listOf("kimi", "moonshot")),
        ProviderPreset("Zhipu GLM", ProviderConfig.Kind.OpenAiCompat, "https://open.bigmodel.cn/api/paas/v4", caps(), familyTokens = listOf("glm")),
        // The Coding Plan key is separate from the standard API; for the OpenAI Chat Completion address, see Zhipu's Coding Plan integration guide.
        ProviderPreset("Zhipu GLM Coding Plan", ProviderConfig.Kind.OpenAiCompat, "https://open.bigmodel.cn/api/coding/paas/v4", caps(), familyTokens = listOf("glm")),
        // Domestic site; reasoning is by default written in <think> in the reply body, and kept as is in the history
        ProviderPreset("MiniMax", ProviderConfig.Kind.OpenAiCompat, "https://api.minimax.cn/v1", caps(vision = true, context = 200_000), familyTokens = listOf("minimax")),
        // Doubao: for the model name enter the model ID or the inference endpoint ID (ep-...); this provider may not offer a list API, and when it cannot list, type it in
        ProviderPreset("Volcengine Ark", ProviderConfig.Kind.OpenAiCompat, "https://ark.cn-beijing.volces.com/api/v3", caps(vision = true, context = 128_000), familyTokens = listOf("doubao")),
        // Hosts many open-source models; whether they can see images depends on the model
        ProviderPreset("SiliconFlow", ProviderConfig.Kind.OpenAiCompat, "https://api.siliconflow.cn/v1", caps()),
        ProviderPreset("StepFun", ProviderConfig.Kind.OpenAiCompat, "https://api.stepfun.com/v1", caps(), familyTokens = listOf("step")),
        // Hunyuan's new models are on TokenHub (the old api.hunyuan.cloud.tencent.com no longer gets new models)
        ProviderPreset("Tencent Hunyuan", ProviderConfig.Kind.OpenAiCompat, "https://tokenhub.tencentmaas.com/v1", caps(context = 256_000), familyTokens = listOf("hunyuan")),
        // The key is the bce-v3/... string generated in the console, sent as Bearer
        ProviderPreset("Baidu Qianfan", ProviderConfig.Kind.OpenAiCompat, "https://qianfan.baidubce.com/v2", caps(), familyTokens = listOf("ernie")),
        ProviderPreset("Custom", ProviderConfig.Kind.OpenAiCompat, "", caps()),
    )

    val custom: ProviderPreset get() = all.last()

    /** When several presets share a host, picks the closer one by the length of identical path segments; when root addresses tie, preset order is kept. */
    private fun pathOverlap(presetUrl: String, inputUrl: String): Int {
        val preset = presetUrl.trimEnd('/').toHttpUrlOrNull()?.pathSegments?.filter { it.isNotBlank() } ?: return 0
        val input = inputUrl.trim().toHttpUrlOrNull()?.pathSegments?.filter { it.isNotBlank() } ?: return 0
        return preset.indices.count { preset[it] == input.getOrNull(it) }
    }
}
