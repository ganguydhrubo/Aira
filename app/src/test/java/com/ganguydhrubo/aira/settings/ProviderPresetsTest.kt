package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.ui.models.AddForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ProviderPresetsTest {
    @get:Rule val texts = PlainTexts()

    private fun preset(label: String) = ProviderPresets.all.single { it.label == label }

    /** Addresses and names are not duplicated (presets are recognised by address); cloud ones all use https, plain http is only for services running on your own machine. */
    @Test fun urlsAreUniqueAndOnlySelfHostedUsePlainHttp() {
        val withUrl = ProviderPresets.all.filter { it.baseUrl.isNotEmpty() }
        assertEquals(withUrl.size, withUrl.map { it.baseUrl }.distinct().size)
        assertEquals(ProviderPresets.all.size, ProviderPresets.all.map { it.label }.distinct().size)
        withUrl.forEach { p ->
            if (p.selfHosted) assertTrue(p.label, p.baseUrl.startsWith("http://127.0.0.1:"))
            else assertTrue(p.label, p.baseUrl.startsWith("https://"))
            assertEquals(p, ProviderPresets.forBaseUrl(p.baseUrl))
        }
    }

    /** Self-run services: the address can be changed, the Key can be left empty, and the name still uses the preset name; cloud preset addresses cannot be changed and the Key is required. */
    @Test fun selfHostedPresetsHaveEditableUrlAndOptionalKey() {
        val ollama = AddForm.of(preset("Ollama")).copy(baseUrl = "http://192.168.1.20:11434/v1")
        assertTrue(ollama.urlEditable)
        assertFalse(ollama.keyRequired)
        assertTrue("Can test without a Key", ollama.canTest)
        assertEquals("Ollama", ollama.providerName)
        val openAi = AddForm.of(preset("OpenAI"))
        assertFalse(openAi.urlEditable)
        assertTrue(openAi.keyRequired)
        assertFalse(openAi.canTest)
        assertTrue(openAi.copy(apiKey = "sk").canTest)
    }

    /** A matching host name identifies the provider (path ignored); self-run services and unrecognised addresses do not count. */
    @Test fun presetByHost() {
        assertEquals("Gemini", ProviderPresets.forHost("https://generativelanguage.googleapis.com")?.label)
        assertEquals("Gemini", ProviderPresets.forHost(" https://generativelanguage.googleapis.com/v1beta/openai/ ")?.label)
        assertEquals("Anthropic", ProviderPresets.forHost("https://api.anthropic.com/v1")?.label)
        assertEquals("OpenAI", ProviderPresets.forHost("https://api.openai.com")?.label)
        assertEquals("DeepSeek", ProviderPresets.forHost("https://api.deepseek.com/v1")?.label)
        assertEquals("Zhipu GLM", ProviderPresets.forHost("https://open.bigmodel.cn/api/paas/v4")?.label)
        assertEquals("Zhipu GLM Coding Plan", ProviderPresets.forHost("https://open.bigmodel.cn/api/coding/paas/v4")?.label)
        assertNull(ProviderPresets.forHost("https://models.example.com/v1"))
        assertNull(ProviderPresets.forHost("http://127.0.0.1:11434/v1"))
        assertNull(ProviderPresets.forHost("not a url"))
        // Every preset that has an address and is not self-run recognises itself
        ProviderPresets.all.filter { it.baseUrl.isNotEmpty() && !it.selfHosted }.forEach {
            assertEquals(it.label, ProviderPresets.forHost(it.baseUrl)?.label)
        }
    }

    /** Both DeepSeek V4 models have a 1M context: with the old default window of 64k, compression rewrote the prefix often and the whole prefix cache was invalidated. */
    @Test fun deepSeekPresetUsesTheFullWindow() {
        val deepseek = preset("DeepSeek")
        assertEquals(1_000_000, deepseek.capabilities.contextTokens)
        assertFalse(deepseek.capabilities.vision)
    }

    /** Preset thinking tiers come only from the official docs: the possible DeepSeek reasoning_effort values are none/low/high/max (none turns thinking off), and aliases are not preset. */
    @Test fun reasoningLevelsAreCuratedAndOfficialOnly() {
        assertEquals(listOf("none", "low", "high", "max"), preset("DeepSeek").reasoningLevels)
        // Vendors that are not verified are never preset, and the UI still shows no tiers (see ReasoningOptions)
        ProviderPresets.all.filter { it.label != "DeepSeek" }.forEach { p ->
            assertEquals(p.label, emptyList<String>(), p.reasoningLevels)
        }
    }

    @Test fun openDesignGoUsesTheCompatibleEndpointAndRequiresTheUsersKey() {
        val go = preset("OpenDesign Go")
        assertEquals(ProviderConfig.Kind.OpenAiCompat, go.kind)
        assertEquals("https://amr-link.open-design.ai/v1", go.baseUrl)
        assertTrue(go.familyTokens.isEmpty())
        assertEquals(go, ProviderPresets.forHost("https://amr-link.open-design.ai/v1/models"))
        val form = AddForm.of(go)
        assertTrue(form.keyRequired)
        assertFalse(form.canTest)
        assertTrue(form.copy(apiKey = "test-key").canTest)
    }

    /** The Coding Plan Key is not interchangeable with the standard API; the address must land on the officially separate OpenAI-compatible endpoint. */
    @Test fun codingPlanUsesItsOwnDocumentedEndpoint() {
        val standard = preset("Zhipu GLM")
        val coding = preset("Zhipu GLM Coding Plan")
        assertEquals("https://open.bigmodel.cn/api/coding/paas/v4", coding.baseUrl)
        assertEquals(ProviderConfig.Kind.OpenAiCompat, coding.kind)
        assertNotEquals(standard.baseUrl, coding.baseUrl)
    }

    /** The Cloudflare Workers AI preset requires the user to replace {account_id}, the address is editable, and it can match the actual endpoint by template. */
    @Test fun cloudflarePresetRequiresAccountIdAndHasEditableUrl() {
        val cf = preset("Cloudflare Workers AI")
        assertEquals(ProviderConfig.Kind.OpenAiCompat, cf.kind)
        assertTrue(cf.capabilities.vision)
        assertTrue(cf.familyTokens.contains("llama-3.3"))
        assertTrue(cf.urlEditable)

        val form = AddForm.of(cf)
        assertTrue(cf.urlEditable)
        assertTrue(form.isCloudflare)
        assertFalse("Cloudflare shows the Account ID input on its own and hides the raw URL input box", form.urlEditable)
        assertTrue(form.keyRequired)
        assertEquals(tr(com.ganguydhrubo.aira.R.string.model_url_account_id), form.urlProblem)
        assertFalse(form.canTest)

        val filledForm = form.copy(
            baseUrl = "https://api.cloudflare.com/client/v4/accounts/test_account_id_123/ai/v1",
            apiKey = "test_key",
        )
        assertNull(filledForm.urlProblem)
        assertTrue(filledForm.canTest)

        assertEquals(cf, ProviderPresets.forBaseUrl("https://api.cloudflare.com/client/v4/accounts/test_account_id_123/ai/v1"))
        assertEquals(cf, ProviderPresets.forHost("https://api.cloudflare.com/client/v4/accounts/test_account_id_123/ai/v1"))
    }
}
