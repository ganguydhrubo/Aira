package com.ganguydhrubo.aira.voice

import com.ganguydhrubo.aira.core.model.ListedModel
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The grouping on the "Speech to text" selection page and the two lines on the settings card. */
class SpeechOptionsTest {
    @get:Rule val texts = PlainTexts()

    private val openAi = Provider(
        "p1", "OpenAI", ProviderConfig.Kind.OpenAiCompat, "https://api.openai.com/v1",
        listOf(ListedModel("gpt-4o"), ListedModel("whisper-1"), ListedModel("gpt-4o-mini")),
    )
    private val anthropic = Provider("p2", "Claude", ProviderConfig.Kind.Anthropic, "https://api.anthropic.com", listOf(ListedModel("claude-x")))
    private val noList = Provider("p3", "Relay", ProviderConfig.Kind.OpenAiCompat, "https://relay.example/v1", emptyList())

    @Test fun anthropicIsNotOffered() {
        val groups = SpeechOptions.groups(listOf(openAi, anthropic, noList))
        assertEquals(listOf("p1", "p3"), groups.map { it.provider.id })
    }

    @Test fun allModelsListedWithoutNameFilter() {
        val g = SpeechOptions.groups(listOf(openAi)).single()
        assertEquals(listOf("gpt-4o", "whisper-1", "gpt-4o-mini"), g.models)
    }

    @Test fun providerWithoutListStillGetsAGroup() {
        val g = SpeechOptions.groups(listOf(noList)).single()
        assertTrue(g.models.isEmpty())
    }

    @Test fun ttsMarksDoNotFilterModelsOrHideSelection() {
        val mixed = openAi.copy(
            models = openAi.models.orEmpty() + ListedModel("speech-local") + ListedModel("speech-tts"),
            ttsModels = setOf("speech-local"),
        )
        val ttsOnly = openAi.copy(id = "speech-out", models = listOf(ListedModel("speech-local")), ttsModels = setOf("speech-local"))
        val groups = SpeechOptions.groups(listOf(mixed, ttsOnly))
        assertEquals(listOf("p1", "speech-out"), groups.map { it.provider.id })
        assertEquals(listOf("gpt-4o", "whisper-1", "gpt-4o-mini", "speech-local", "speech-tts"), groups.first().models)

        // A model marked ttsModels can still transcribe by explicit choice; summary no longer shows not set because of it
        val choice = SpeechChoice.Provider(ttsOnly.id, "speech-local", TranscribeMethod.AudioTranscriptions)
        assertEquals("speech-local", SpeechOptions.summary(choice, SystemCapability(false, false), listOf(ttsOnly)).title)
    }

    @Test fun autoWithSystemShowsPhoneAndOffline() {
        val s = SpeechOptions.summary(SpeechChoice.Auto, SystemCapability(available = true, onDevice = true), listOf(openAi))
        assertEquals("Built into the phone", s.title)
        assertEquals("Works offline", s.sub)
        assertTrue(s.subOk)
    }

    @Test fun autoWithoutSystemIsUnset() {
        val s = SpeechOptions.summary(SpeechChoice.Auto, SystemCapability(false, false), listOf(openAi))
        assertEquals("Not set", s.title)
        assertNull(s.sub)
    }

    @Test fun silentSystemSaysNotResponding() {
        val silent = SystemCapability(available = true, onDevice = true, responsive = false)
        for (choice in listOf(SpeechChoice.Auto, SpeechChoice.System)) {
            val s = SpeechOptions.summary(choice, silent, listOf(openAi))
            assertEquals("Built into the phone", s.title)
            assertEquals("Not responding", s.sub)
            assertFalse(s.subOk)
        }
    }

    @Test fun missingProviderIsUnset() {
        val choice = SpeechChoice.Provider("gone", "whisper-1", TranscribeMethod.AudioTranscriptions)
        val s = SpeechOptions.summary(choice, SystemCapability(true, true), listOf(openAi))
        assertEquals("Not set", s.title)
    }

    @Test fun providerChoiceShowsModelAndProviderName() {
        val choice = SpeechChoice.Provider("p1", "whisper-1", TranscribeMethod.AudioTranscriptions)
        val s = SpeechOptions.summary(choice, SystemCapability(true, true), listOf(openAi))
        assertEquals("whisper-1", s.title)
        assertEquals("OpenAI", s.sub)
    }

    @Test fun offShowsNone() {
        assertEquals("None", SpeechOptions.summary(SpeechChoice.Off, SystemCapability(true, true), emptyList()).title)
    }
}
