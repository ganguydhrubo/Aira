package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptAuth
import com.ganguydhrubo.aira.core.net.LocalHosts
import com.ganguydhrubo.aira.core.model.usage.AllowanceSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class AllowanceRoute(
    val source: AllowanceSource? = null,
    val dashboard: String? = null,
    val selfHosted: Boolean = false,
) {
    companion object {
        fun forProvider(provider: Provider): AllowanceRoute {
            when (provider.kind) {
                ProviderConfig.Kind.ChatGpt -> return AllowanceRoute(dashboard = ChatGptAuth.USAGE_URL)
                ProviderConfig.Kind.Xai -> return AllowanceRoute(dashboard = "https://grok.com/?_s=usage")
                else -> Unit
            }
            val url = provider.baseUrl.trim().toHttpUrlOrNull() ?: return AllowanceRoute()
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) {
                return AllowanceRoute()
            }
            val preset = ProviderPresets.forBaseUrl(url.toString())
            if (LocalHosts.bypassesProxy(url.host) && (preset?.selfHosted == true || provider.name in selfHostedNames)) {
                return AllowanceRoute(selfHosted = true)
            }
            // DeepSeek lists both the address without /v1 and the one with /v1 as official endpoints.
            val label = if (url.toString().trimEnd('/') == "https://api.deepseek.com/v1") "DeepSeek" else preset?.label
            return when (label) {
                "DeepSeek" -> AllowanceRoute(AllowanceSource.DeepSeek, "https://platform.deepseek.com/usage")
                "Kimi" -> AllowanceRoute(AllowanceSource.Kimi, "https://platform.kimi.com/console/account")
                "SiliconFlow" -> AllowanceRoute(AllowanceSource.SiliconFlow, "https://cloud.siliconflow.cn/expensebill")
                "OpenRouter" -> AllowanceRoute(AllowanceSource.OpenRouter, "https://openrouter.ai/settings/credits")
                "OpenDesign Go" -> AllowanceRoute(dashboard = "https://open-design.ai/cloud/dashboard")
                "Qwen (Alibaba Cloud)" -> AllowanceRoute(dashboard = "https://bailian.console.aliyun.com/")
                "Zhipu GLM" -> AllowanceRoute(dashboard = "https://bigmodel.cn/finance/overview")
                "Zhipu GLM Coding Plan" -> AllowanceRoute(dashboard = "https://www.bigmodel.cn/usercenter/glm-coding/usage")
                "Volcengine Ark" -> AllowanceRoute(dashboard = "https://console.volcengine.com/finance/overview")
                "MiniMax" -> AllowanceRoute(dashboard = "https://platform.minimax.cn/user-center/payment/balance")
                "StepFun" -> AllowanceRoute(dashboard = "https://platform.stepfun.com/")
                "Tencent Hunyuan" -> AllowanceRoute(dashboard = "https://console.cloud.tencent.com/tokenhub")
                "Baidu Qianfan" -> AllowanceRoute(dashboard = "https://console.bce.baidu.com/finance/")
                "OpenCode Go" -> AllowanceRoute(dashboard = "https://opencode.ai/console")
                "Anthropic" -> AllowanceRoute(dashboard = "https://platform.claude.com/cost")
                "Gemini" -> AllowanceRoute(dashboard = "https://aistudio.google.com/usage")
                "OpenAI" -> AllowanceRoute(dashboard = "https://platform.openai.com/settings/organization/billing/overview")
                "xAI" -> AllowanceRoute(dashboard = "https://console.x.ai/")
                "Mistral" -> AllowanceRoute(dashboard = "https://admin.mistral.ai/organization/usage")
                "Groq" -> AllowanceRoute(dashboard = "https://console.groq.com/settings/billing")
                "Cloudflare Workers AI" -> AllowanceRoute(dashboard = "https://dash.cloudflare.com/")
                else -> AllowanceRoute()
            }
        }

        private val selfHostedNames = ProviderPresets.all.filter { it.selfHosted }.map { it.label }.toSet()
    }
}
