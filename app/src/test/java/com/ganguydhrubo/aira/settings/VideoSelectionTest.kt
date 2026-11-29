package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.model.ArkSeedance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoSelectionTest {
    private val ark = Provider("ark", "Volcengine Ark", ProviderConfig.Kind.OpenAiCompat, "https://ark.cn-beijing.volces.com/api/v3")
    private val deepseek = Provider("ds", "DeepSeek", ProviderConfig.Kind.OpenAiCompat, "https://api.deepseek.com")
    private val relay = Provider("relay", "Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.example.com/api/v3")
    private val arkCodingPlan = Provider("ark-cp", "Ark Coding Plan", ProviderConfig.Kind.OpenAiCompat, "https://ark.cn-beijing.volces.com/api/coding/v3")
    private val arkHttp = Provider("ark-http", "Ark http", ProviderConfig.Kind.OpenAiCompat, "http://ark.cn-beijing.volces.com/api/v3")

    @Test fun onlyProvidersThatDeclareVideoGenerationAreOffered() {
        val offered = VideoProviders.compatible(listOf(deepseek, ark, relay, arkCodingPlan, arkHttp))
        assertEquals(listOf("ark"), offered.map { it.provider.id })
        assertEquals(ArkSeedance, offered.single().backend)
    }

    @Test fun theArkPresetIsNamedWhenNoServiceCanGenerate() {
        assertTrue(VideoProviders.presetLabels().contains("Volcengine Ark"))
    }

    @Test fun aCompatibleChoiceResolvesWithTheModelsDeclaredCapabilities() {
        val selection = VideoProviders.resolve(VideoChoice("ark", " doubao-seedance-2-5-260628 ", ArkSeedance.id), listOf(ark))
        selection as VideoSelection.Ready
        assertEquals("doubao-seedance-2-5-260628", selection.model)
        assertEquals(4..30, selection.capabilities.durations)
        assertTrue("4k" in selection.capabilities.resolutions)
    }

    @Test fun aChoiceWithoutAModelIsNotReady() {
        val selection = VideoProviders.resolve(VideoChoice("ark", "  ", ArkSeedance.id), listOf(ark))
        assertEquals(VideoSelection.NoModel(VideoProvider(ark, ArkSeedance)), selection)
    }

    @Test fun aRemovedProviderMakesTheChoiceStale() {
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.ProviderRemoved),
            VideoProviders.resolve(VideoChoice("gone", "m", ArkSeedance.id), listOf(ark)),
        )
    }

    @Test fun aProviderWhoseAddressChangedIsNoLongerUsed() {
        // Same provider ID but the address was changed to a relay: a Seedance request must no longer be sent there
        val moved = ark.copy(baseUrl = "https://relay.example.com/api/v3")
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible),
            VideoProviders.resolve(VideoChoice("ark", "doubao-seedance-2-0-260128", ArkSeedance.id), listOf(moved)),
        )
    }

    @Test fun aChoiceSavedForANonVideoProviderIsStale() {
        // The old settings page listed all providers, so one that cannot generate video may have been saved
        assertEquals(
            VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible),
            VideoProviders.resolve(VideoChoice("ds", "m", ArkSeedance.id), listOf(deepseek)),
        )
    }
}
