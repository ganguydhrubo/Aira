package com.ganguydhrubo.aira.voice.ui

import com.ganguydhrubo.aira.settings.FeatureFlagsCapsuleTest
import com.ganguydhrubo.aira.settings.VoiceSettings
import com.ganguydhrubo.aira.voice.model.MemoryVoiceCatalogBackend
import com.ganguydhrubo.aira.voice.model.TtsBinding
import com.ganguydhrubo.aira.voice.model.TtsProtocol
import com.ganguydhrubo.aira.voice.model.VoiceAccount
import com.ganguydhrubo.aira.voice.model.VoiceCapability
import com.ganguydhrubo.aira.voice.model.VoiceCatalogStore
import com.ganguydhrubo.aira.voice.model.VoiceModel
import com.ganguydhrubo.aira.voice.model.VoiceModelRef
import com.ganguydhrubo.aira.voice.model.VoiceService
import com.ganguydhrubo.aira.voice.model.voiceTestEnvironment
import org.junit.Assert.assertEquals
import org.junit.Test

/** When the read-aloud model is changed the voice goes back to the new model's own default ([selectReadAloud]); re-choosing the same one changes nothing. */
class ReadAloudSelectionTest {
    private val catalog = VoiceCatalogStore(MemoryVoiceCatalogBackend(), migrated = true).apply {
        upsertService(VoiceService("a", "A", VoiceAccount.None))
        upsertService(VoiceService("b", "B", VoiceAccount.None))
        upsertModel(VoiceModel("a", "m", "M", tts = TtsBinding(TtsProtocol.OpenAiSpeech, endpoint = "http://a/v1")))
        upsertModel(VoiceModel("b", "m", "M", tts = TtsBinding(TtsProtocol.OpenAiSpeech, endpoint = "http://b/v1", voice = "own")))
    }
    private val environment = voiceTestEnvironment(catalog)
    private val settings = VoiceSettings(FeatureFlagsCapsuleTest.MemoryPrefs())
    private val a = VoiceModelRef("a", "m", VoiceCapability.TTS)
    private val b = VoiceModelRef("b", "m", VoiceCapability.TTS)

    @Test fun `picking another model drops the voice chosen for the previous one`() {
        selectReadAloud(environment, settings, a)
        settings.setVoice("alloy")

        selectReadAloud(environment, settings, a)
        assertEquals("alloy", settings.state.value.voice)

        selectReadAloud(environment, settings, b)
        assertEquals(b, catalog.state.value.selections.tts)
        assertEquals("", settings.state.value.voice)
    }

    @Test fun `while the old settings are still in charge the voice is left alone`() {
        // The migration did not succeed: read-aloud still reads with the voice recorded in the old choice, and whatever is chosen here must not clear it
        val legacy = VoiceCatalogStore(MemoryVoiceCatalogBackend(), migrated = false).apply {
            upsertService(VoiceService("a", "A", VoiceAccount.None))
            upsertModel(VoiceModel("a", "m", "M", tts = TtsBinding(TtsProtocol.OpenAiSpeech, endpoint = "http://a/v1")))
        }
        settings.setVoice("mine")

        selectReadAloud(voiceTestEnvironment(legacy), settings, a)

        assertEquals("mine", settings.state.value.voice)
    }

    @Test fun `a failed catalog write keeps the old model and its voice`() {
        val backend = object : com.ganguydhrubo.aira.voice.model.VoiceCatalogBackend {
            var value: String? = null
            var fail = false
            override fun read(): String? = value
            override fun write(value: String): Boolean {
                if (fail) return false
                this.value = value
                return true
            }
        }
        val store = VoiceCatalogStore(backend, migrated = true).apply {
            upsertService(VoiceService("a", "A", VoiceAccount.None))
            upsertService(VoiceService("b", "B", VoiceAccount.None))
            upsertModel(VoiceModel("a", "m", "M", tts = TtsBinding(TtsProtocol.OpenAiSpeech, endpoint = "http://a/v1")))
            upsertModel(VoiceModel("b", "m", "M", tts = TtsBinding(TtsProtocol.OpenAiSpeech, endpoint = "http://b/v1")))
        }
        val env = voiceTestEnvironment(store)
        selectReadAloud(env, settings, a)
        settings.setVoice("alloy")
        backend.fail = true

        val error = runCatching { selectReadAloud(env, settings, b) }.exceptionOrNull()

        org.junit.Assert.assertTrue(error is IllegalStateException)
        assertEquals(a, store.state.value.selections.tts)
        assertEquals("alloy", settings.state.value.voice)
    }
}
