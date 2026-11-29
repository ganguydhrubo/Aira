package com.ganguydhrubo.aira.voice

import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderConfig
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TranscriberTest {
    private val server = MockWebServer().apply { start() }
    private val t = Transcriber(OkHttpClient())

    @After fun stop() = server.shutdown()

    private fun provider(kind: ProviderConfig.Kind, suffix: String) =
        Provider("p", "P", kind, server.url(suffix).toString().trimEnd('/'))

    private val wav = Wav.silence(100)

    /** Transcription no longer refuses by a ttsModels marker or the model name: the old marker is kept only as serialisation legacy data and does not affect runtime. */
    @Test fun transcriptionHonorsNoTtsMarkingOrNameFilter() = runBlocking {
        val p = provider(ProviderConfig.Kind.OpenAiCompat, "/v1").copy(ttsModels = setOf("custom"))
        server.enqueue(MockResponse().setBody("""{"text":"Recognised"}"""))
        val out = t.transcribe(p, null, "custom", TranscribeMethod.AudioTranscriptions, wav, null)
        assertEquals("Recognised", out)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun audioTranscriptionsSendsMultipart() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"text":"Hello"}"""))
        val out = t.transcribe(provider(ProviderConfig.Kind.OpenAiCompat, "/v1"), "k", "whisper-1", TranscribeMethod.AudioTranscriptions, wav, "zh")
        val r = server.takeRequest()
        assertEquals("/v1/audio/transcriptions", r.path)
        assertEquals("Bearer k", r.getHeader("Authorization"))
        val body = r.body.readUtf8()
        assertTrue(body.contains("name=\"model\""))
        assertTrue(body.contains("whisper-1"))
        assertTrue(body.contains("name=\"language\""))
        assertEquals("Hello", out)
    }

    @Test
    fun chatInputAudioParsesChoice() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"Rain today"}}]}"""))
        val out = t.transcribe(provider(ProviderConfig.Kind.OpenAiCompat, "/v1"), "k", "m", TranscribeMethod.ChatInputAudio, wav, null)
        val r = server.takeRequest()
        assertEquals("/v1/chat/completions", r.path)
        assertTrue(r.body.readUtf8().contains("input_audio"))
        assertEquals("Rain today", out)
    }

    @Test
    fun geminiInlineParses() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"hello"}]}}]}"""))
        val out = t.transcribe(provider(ProviderConfig.Kind.Gemini, ""), "k", "gemini-x", TranscribeMethod.GeminiInline, wav, null)
        val r = server.takeRequest()
        assertEquals("/v1beta/models/gemini-x:generateContent", r.path)
        assertEquals("k", r.getHeader("x-goog-api-key"))
        assertTrue(r.body.readUtf8().contains("inline_data"))
        assertEquals("hello", out)
    }

    @Test
    fun chatInputAudioUriSendsDataUri() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Sunny tomorrow"}}]}"""))
        val out = t.transcribe(provider(ProviderConfig.Kind.OpenAiCompat, "/v1"), "k", "m", TranscribeMethod.ChatInputAudioUri, wav, null)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains("\"data\":\"data:audio/wav;base64,"))
        assertTrue(body, body.contains("\"format\":\"wav\""))
        assertEquals("Sunny tomorrow", out)
    }

    @Test
    fun chatInputAudioOnlySendsNoInstruction() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Sunny tomorrow"}}]}"""))
        val out = t.transcribe(provider(ProviderConfig.Kind.OpenAiCompat, "/v1"), "k", "m", TranscribeMethod.ChatInputAudioOnly, wav, null)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains("data:audio/wav;base64,"))
        assertFalse(body, body.contains("\"type\":\"text\""))
        assertEquals("Sunny tomorrow", out)
    }

    @Test
    fun chatInputAudioSendsRawBase64() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"x"}}]}"""))
        t.transcribe(provider(ProviderConfig.Kind.OpenAiCompat, "/v1"), "k", "m", TranscribeMethod.ChatInputAudio, wav, null)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, "\"input_audio\"" in body)
        assertFalse(body, body.contains("data:audio"))
    }

    @Test
    fun unauthorizedMapsToKey() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key"}}"""))
        try {
            t.transcribe(provider(ProviderConfig.Kind.OpenAiCompat, "/v1"), "k", "m", TranscribeMethod.AudioTranscriptions, wav, null)
            fail()
        } catch (e: ModelError) {
            assertTrue(e is ModelError.Auth)
        }
    }
}
