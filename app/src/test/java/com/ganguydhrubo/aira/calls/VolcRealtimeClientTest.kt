package com.ganguydhrubo.aira.calls

import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolcRealtimeClientTest {
    @Test fun fullDuplexWaitsForSessionAckAndSuppressesInterruptedPcm() = runBlocking {
        withServer { server, http ->
            val messages = Channel<JsonObject>(16)
            val serverSocket = CompletableDeferred<WebSocket>()
            val protocolClosed = CompletableDeferred<Unit>()
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { serverSocket.complete(webSocket) }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val frame = Json.parseToJsonElement(text).jsonObject
                    check(messages.trySend(frame).isSuccess)
                    if (frame.type == "session.close") webSocket.send("""{"type":"session.closed"}""")
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { protocolClosed.complete(Unit) }
            }))
            val transport = transport(server, http)
            val connect = async { transport.connect(VolcRealtimeCredentials(apiKey = "test-key"), VolcRealtimeConfig("Aira speaks plainly.")) }
            val socket = withTimeout(3_000) { serverSocket.await() }
            val create = withTimeout(3_000) { messages.receive() }
            assertEquals("session.create", create.type)
            assertFalse(connect.isCompleted)
            assertTrue(messages.tryReceive().isFailure)
            val request = server.takeRequest(3, TimeUnit.SECONDS)!!
            assertEquals("/api/v3/duplex/realtime/dialogue", request.path)
            assertEquals("test-key", request.getHeader("X-Api-Key"))
            assertNull(request.getHeader("X-Api-Resource-Id"))
            assertNull(request.getHeader("X-Api-App-Id"))
            assertNull(request.getHeader("Authorization"))
            val sessionConfig = create.getValue("session").jsonObject
            assertEquals("1.2.6.1", sessionConfig.getValue("model").jsonPrimitive.content)
            assertEquals("Aira speaks plainly.", sessionConfig.getValue("instructions").jsonPrimitive.content)
            val audioConfig = sessionConfig.getValue("audio").jsonObject
            val input = audioConfig.getValue("input").jsonObject.getValue("format").jsonObject
            val output = audioConfig.getValue("output").jsonObject
            assertEquals("pcm", input.getValue("type").jsonPrimitive.content)
            assertEquals(16_000, input.getValue("rate").jsonPrimitive.int)
            assertEquals("pcm_s16le", output.getValue("format").jsonObject.getValue("type").jsonPrimitive.content)
            assertEquals(24_000, output.getValue("format").jsonObject.getValue("rate").jsonPrimitive.int)
            assertEquals("zh_female_vv_jupiter_bigtts", output.getValue("voice").jsonPrimitive.content)

            socket.send("""{"type":"session.created","session":{"id":"mock-dialog"}}""")
            val session = withTimeout(3_000) { connect.await() }
            val observed = Channel<VolcRealtimeEvent>(32)
            val collect = async { session.events.collect { observed.send(it) } }

            val config = CallConfig(greeting = "Hello")
            assertTrue(session.sendGreeting(CallPolicy.spokenGreeting(config.greeting, hasTask = false)))
            val greet = withTimeout(3_000) { messages.receive() }
            assertEquals("speech_text_buffer.commit", greet.type)
            assertEquals("Hello", greet.getValue("text").jsonPrimitive.content)
            val pcm = ByteArray(VolcRealtimeClient.INPUT_CHUNK_BYTES + 4) { it.toByte() }
            assertFalse(session.sendPcm16(pcm, 3))
            assertTrue(session.sendPcm16(pcm, VolcRealtimeClient.INPUT_CHUNK_BYTES))
            val mic = withTimeout(3_000) { messages.receive() }
            assertEquals("input_audio_buffer.append", mic.type)
            assertArrayEquals(pcm.copyOf(640), Base64.getDecoder().decode(mic.getValue("audio").jsonPrimitive.content))
            assertTrue(session.setMuted(true))
            assertFalse(session.sendPcm16(pcm))
            assertEquals("input_audio_mute.commit", withTimeout(3_000) { messages.receive() }.type)
            assertTrue(session.setMuted(false))
            assertEquals("input_audio_unmute.commit", withTimeout(3_000) { messages.receive() }.type)

            listOf(
                """{"type":"response.output_audio.started","response_id":"old"}""",
                """{"type":"response.output_audio.delta","response_id":"old","delta":"AQI="}""",
                """{"type":"conversation.item.input_audio_transcription.started","item_id":"user-1"}""",
                """{"type":"response.output_audio.delta","response_id":"old","delta":"AgI="}""",
                """{"type":"conversation.item.input_audio_transcription.delta","item_id":"user-1","delta":"Hello"}""",
                """{"type":"conversation.item.input_audio_transcription.delta","item_id":"user-1","delta":"Hello there"}""",
                """{"type":"conversation.item.input_audio_transcription.completed","item_id":"user-1","transcript":"Hello there."}""",
                """{"type":"response.output_audio.started","response_id":"new"}""",
                // The previous response's cancel acknowledgment may follow the replacement's start.
                """{"type":"response.canceled","response_id":"old"}""",
                """{"type":"response.output_audio.delta","response_id":"old","delta":"AgI="}""",
                """{"type":"response.output_audio.delta","response_id":"new","delta":"AwQ="}""",
                """{"type":"response.output_text.delta","delta":"Good day"}""",
                """{"type":"response.output_text.done","text":"Good day"}""",
                """{"type":"response.output_audio.done","response_id":"new"}""",
                """{"type":"response.canceled"}""",
            ).forEach { assertTrue(socket.send(it)) }
            withTimeout(3_000) {
                assertEquals(VolcRealtimeEvent.AssistantAudioStarted, observed.receive())
                assertArrayEquals(byteArrayOf(1, 2), (observed.receive() as VolcRealtimeEvent.Audio).pcm)
                assertEquals(VolcRealtimeEvent.UserSpeaking, observed.receive())
                assertEquals(VolcRealtimeEvent.UserTranscript("Hello", false), observed.receive())
                assertEquals(VolcRealtimeEvent.UserTranscript("Hello there", false), observed.receive())
                assertEquals(VolcRealtimeEvent.UserTranscript("Hello there.", true), observed.receive())
                assertEquals(VolcRealtimeEvent.UserSpeechEnded, observed.receive())
                assertEquals(VolcRealtimeEvent.AssistantAudioStarted, observed.receive())
                assertArrayEquals(byteArrayOf(3, 4), (observed.receive() as VolcRealtimeEvent.Audio).pcm)
                assertEquals(VolcRealtimeEvent.AssistantTranscript("Good day"), observed.receive())
                assertEquals(VolcRealtimeEvent.AssistantTextEnded, observed.receive())
                assertEquals(VolcRealtimeEvent.AssistantAudioEnded, observed.receive())
                assertEquals(VolcRealtimeEvent.AssistantInterrupted, observed.receive())
            }

            session.close()
            session.close()
            assertFalse(session.sendPcm16(pcm))
            assertFalse(session.sendGreeting("again"))
            withTimeout(3_000) {
                assertEquals("session.close", messages.receive().type)
                protocolClosed.await()
                session.awaitClosed()
                assertEquals(VolcRealtimeEvent.Closed, observed.receive())
                collect.await()
            }
            assertTrue(messages.tryReceive().isFailure)
        }
    }

    @Test fun userTurnObservationsDistinguishCommitEmptyAndFailureWithoutSendingCommands() = runBlocking {
        withServer { server, http ->
            val prefix = "conversation.item.input_audio_transcription"
            val limit = 16_384
            val longText = "bye" + "a".repeat(limit)
            val sent = Channel<String>(8)
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val type = Json.parseToJsonElement(text).jsonObject.type
                    check(sent.trySend(type).isSuccess)
                    when (type) {
                        "session.create" -> listOf(
                            """{"type":"session.created"}""",
                            """{"type":"$prefix.delta","delta":"bye"}""",
                            """{"type":"input_audio_buffer.committed"}""",
                            """{"type":"$prefix.completed"}""",
                            """{"type":"$prefix.completed","transcript":"$longText"}""",
                            """{"type":"$prefix.completed","transcript":"   "}""",
                            """{"type":"$prefix.delta","delta":"bye"}""",
                            """{"type":"$prefix.failed"}""",
                            """{"type":"$prefix.completed","text":"bye"}""",
                        ).forEach { webSocket.send(it) }
                        "session.close" -> webSocket.send("""{"type":"session.closed"}""")
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, null)
                }
            }))
            val expected = listOf(
                VolcRealtimeEvent.UserTranscript("bye", isFinal = false),
                VolcRealtimeEvent.InputAudioCommitted,
                VolcRealtimeEvent.UserTranscript("bye", isFinal = true),
                VolcRealtimeEvent.UserSpeechEnded,
                VolcRealtimeEvent.UserTranscript(longText.take(limit), isFinal = true, isCompleteFinal = false),
                VolcRealtimeEvent.UserSpeechEnded,
                VolcRealtimeEvent.UserSpeechEnded,
                VolcRealtimeEvent.UserTranscriptionEmpty,
                VolcRealtimeEvent.UserTranscript("bye", isFinal = false),
                VolcRealtimeEvent.UserSpeechEnded,
                VolcRealtimeEvent.UserTranscriptionFailed,
                VolcRealtimeEvent.UserTranscript("bye", isFinal = true),
                VolcRealtimeEvent.UserSpeechEnded,
            )
            val session = transport(server, http).connect(VolcRealtimeCredentials(apiKey = "test-key"))
            try {
                assertEquals(expected, withTimeout(3_000) { session.events.take(expected.size).toList() })
            } finally {
                session.close()
                withTimeout(3_000) { session.awaitClosed() }
            }
            assertEquals("session.create", sent.tryReceive().getOrThrow())
            assertEquals("session.close", sent.tryReceive().getOrThrow())
            assertTrue(sent.tryReceive().isFailure)
        }
    }

    @Test fun legacyAuthenticationAndMissingCloseAckAreBounded() = runBlocking {
        withServer { server, http ->
            val closeSent = CompletableDeferred<Unit>()
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    when (Json.parseToJsonElement(text).jsonObject.type) {
                        "session.create" -> webSocket.send("""{"type":"session.created"}""")
                        "session.close" -> closeSent.complete(Unit)
                    }
                }
            }))
            val session = transport(server, http, closeTimeoutMs = 250).connect(
                VolcRealtimeCredentials(appId = "test-app", accessKey = "test-token"),
            )
            val request = server.takeRequest(3, TimeUnit.SECONDS)!!
            assertEquals("test-app", request.getHeader("X-Api-App-Id"))
            assertEquals("test-token", request.getHeader("X-Api-Access-Key"))
            assertEquals("volc.speech.dialog", request.getHeader("X-Api-Resource-Id"))
            assertNotNull(request.getHeader("X-Api-App-Key"))
            UUID.fromString(request.getHeader("X-Api-Request-Id"))
            assertNull(request.getHeader("X-Api-Key"))
            session.close()
            withTimeout(2_000) {
                closeSent.await()
                session.awaitClosed()
                assertEquals(listOf(VolcRealtimeEvent.Closed), session.events.toList())
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun providerErrorsAreRedactedAndHandshakeTimeoutNeverRetries() = runBlocking {
        withServer { server, http ->
            val credentials = VolcRealtimeCredentials(apiKey = "test-private-key", appId = "test-private-app", accessKey = "test-private-token")
            assertFalse(credentials.toString().contains("test-private"))
            server.enqueue(MockResponse().setResponseCode(403).setBody("test-private-upstream"))
            val rejected = runCatching { transport(server, http).connect(credentials) }.exceptionOrNull() as VolcRealtimeException
            assertEquals(VolcRealtimeException.Kind.AUTH, rejected.kind)
            assertEquals(403L, rejected.code)
            assertFalse(rejected.toString().contains("test-private"))
            val rejectedRequest = server.takeRequest(3, TimeUnit.SECONDS)!!
            assertEquals("test-private-key", rejectedRequest.getHeader("X-Api-Key"))
            assertNull(rejectedRequest.getHeader("X-Api-Access-Key"))

            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
            val timedOut = runCatching {
                transport(server, http, connectTimeoutMs = 250).connect(credentials)
            }.exceptionOrNull() as VolcRealtimeException
            assertEquals(VolcRealtimeException.Kind.TIMEOUT, timedOut.kind)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun redirectNeverForwardsApiKey() = runBlocking {
        withServer { server, http ->
            MockWebServer().use { other ->
                server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/other")))
                val failure = runCatching {
                    transport(server, http).connect(VolcRealtimeCredentials(apiKey = "test-key"))
                }.exceptionOrNull() as VolcRealtimeException
                assertEquals(307L, failure.code)
                assertEquals(0, other.requestCount)
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun aStalledEventConsumerEndsTheSessionWithoutReplayingBufferedAudio() = runBlocking {
        withServer { server, http ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (Json.parseToJsonElement(text).jsonObject.type != "session.create") return
                    webSocket.send("""{"type":"session.created"}""")
                    webSocket.send("""{"type":"response.output_audio.started","response_id":"resp"}""")
                    repeat(40) {
                        webSocket.send("""{"type":"response.output_audio.delta","response_id":"resp","delta":"AQI="}""")
                    }
                }
            }))
            val session = transport(server, http).connect(VolcRealtimeCredentials(apiKey = "test-key"))
            withTimeout(3_000) { session.awaitClosed() }
            val terminal = withTimeout(3_000) { session.events.toList().single() } as VolcRealtimeEvent.Failed
            assertEquals(VolcRealtimeException.Kind.BACKPRESSURE, terminal.error.kind)
            assertFalse(session.sendPcm16(ByteArray(640)))
            assertEquals(1, server.requestCount)
        }
    }

    private val JsonObject.type get() = getValue("type").jsonPrimitive.content

    @Test fun asrSnapshotsReplaceProgressivePrefixesAndPreserveLegitimateRepeats() = runBlocking {
        // The protocol calls setQuestion for ASR delta, but
        // appendAnswer for assistant delta. These are revisable full snapshots.
        val observed = observeFrames(listOf(
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u1"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","delta":"ask"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","delta":"ask tomorrow"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","delta":"ask what time it opens tomorrow"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","delta":"ask what time it opens the day after tomorrow, do not do not book"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"u1"}""",
            """{"type":"response.output_text.delta","delta":"ok"}""",
            """{"type":"response.output_text.delta","delta":"ok"}""",
        ))
        val transcripts = observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>()
        assertEquals(listOf("ask", "ask tomorrow", "ask what time it opens tomorrow", "ask what time it opens the day after tomorrow, do not do not book"),
            transcripts.filterNot { it.isFinal }.map { it.text })
        assertEquals(VolcRealtimeEvent.UserTranscript("ask what time it opens the day after tomorrow, do not do not book", true), transcripts.last())
        assertEquals(listOf("ok", "ok"), observed.filterIsInstance<VolcRealtimeEvent.AssistantTranscript>().map { it.delta })
    }

    @Test fun asrUsesExpectedTextFieldPriorityAndCompletedPayload() = runBlocking {
        val observed = observeFrames(listOf(
            """{"type":"conversation.item.input_audio_transcription.started"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","text":"full snapshot","delta":"cannot append"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","text":"","transcript":"edited snapshot"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","content":"final snapshot"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","delta":"final complete text"}""",
        ))
        assertEquals(listOf("full snapshot", "edited snapshot", "final snapshot", "final complete text"),
            observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().map { it.text })
        assertTrue(observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().last().isCompleteFinal)
    }

    @Test fun completedEventCannotAuthorizeTruncatedSnapshotOrExplicitlyBlankFinal() = runBlocking {
        val tooLong = "x".repeat(16_385)
        val observed = observeFrames(listOf(
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"long"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"long","delta":"$tooLong"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"long"}""",
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"blank"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"blank","delta":"I'm done, go ahead and call"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"blank","text":" "}""",
        ))
        val finals = observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().filter { it.isFinal }
        assertEquals(2, finals.size)
        assertEquals(16_384, finals.first().text.length)
        assertTrue(finals.none { it.isCompleteFinal })
    }

    @Test fun snapshotAuthorizationNeedsCurrentCompletedEventAndNotJustPartialText() = runBlocking {
        val observed = observeFrames(listOf(
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"old"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"old","delta":"I'm done, go ahead and call"}""",
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"current"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"current","delta":"Don't call yet, one more condition"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"old"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"current"}""",
        ))
        val transcripts = observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>()
        assertFalse(transcripts.first().isFinal)
        val finals = transcripts.filter { it.isFinal }
        assertTrue(finals.all { it.isCompleteFinal })
        assertEquals(listOf(false, true), finals.map { it.isCurrentTurn })
        assertEquals(listOf("I'm done, go ahead and call", "Don't call yet, one more condition"), finals.map { it.text })
    }

    @Test fun lateUserFinalIsArchivedOnceWithoutConsumingTheCurrentTurn() = runBlocking {
        val observed = observeFrames(listOf(
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u1"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","delta":"first sentence"}""",
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u2"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u2","delta":"second sentence"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"u1","transcript":"first sentence done"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"u1","transcript":"first sentence done"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","delta":"old increment"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u2","delta":"second sentence continues"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"u2"}""",
        ))
        assertEquals(listOf("first sentence done", "second sentence continues"), observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().filter { it.isFinal }.map { it.text })
        assertEquals(1, observed.count { it == VolcRealtimeEvent.UserSpeechEnded })
        assertEquals(listOf(false, true), observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().filter { it.isFinal }.map { it.isCurrentTurn })
    }

    @Test fun lateUserFailureCannotClearTheCurrentItemsPartialText() = runBlocking {
        val observed = observeFrames(listOf(
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u1"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","delta":"first sentence"}""",
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u2"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u2","delta":"second sentence"}""",
            """{"type":"conversation.item.input_audio_transcription.failed","item_id":"u1"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u2","delta":"second sentence continues"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"u2"}""",
        ))
        assertEquals(listOf("second sentence continues"), observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().filter { it.isFinal }.map { it.text })
        assertEquals(1, observed.count { it == VolcRealtimeEvent.UserSpeechEnded })
        assertEquals(1, observed.count { it == VolcRealtimeEvent.UserTranscriptionFailed })
    }

    @Test fun audioFromTwoInterruptionsAgoCannotReplaceTheThirdResponse() = runBlocking {
        val observed = observeFrames(listOf(
            """{"type":"response.output_audio.started","response_id":"r1"}""",
            """{"type":"response.output_audio.delta","response_id":"r1","delta":"AQI="}""",
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u1"}""",
            """{"type":"response.output_audio.started","response_id":"r2"}""",
            """{"type":"response.output_audio.delta","response_id":"r2","delta":"AwQ="}""",
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u2"}""",
            """{"type":"response.output_audio.started","response_id":"r3"}""",
            """{"type":"response.output_audio.delta","response_id":"r3","delta":"BQY="}""",
            """{"type":"response.output_audio.started","response_id":"r1"}""",
            """{"type":"response.output_audio.delta","response_id":"r1","delta":"Bwg="}""",
            """{"type":"response.canceled","response_id":"r1"}""",
            """{"type":"response.canceled","response_id":"r2"}""",
            """{"type":"response.output_audio.delta","response_id":"r3","delta":"CQo="}""",
            """{"type":"response.output_audio.done","response_id":"r3"}""",
        ))
        assertEquals(listOf(listOf<Byte>(1, 2), listOf<Byte>(3, 4), listOf<Byte>(5, 6), listOf<Byte>(9, 10)), observed.filterIsInstance<VolcRealtimeEvent.Audio>().map { it.pcm.toList() })
        assertEquals(3, observed.count { it == VolcRealtimeEvent.AssistantAudioStarted })
        assertFalse(observed.contains(VolcRealtimeEvent.AssistantInterrupted))
    }

    @Test fun retiredTextBeforeAudioStartsCannotFinishTheReplacementReply() = runBlocking {
        val observed = observeFrames(listOf(
            """{"type":"response.output_text.delta","response_id":"r1","delta":"old start"}""",
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u1"}""",
            """{"type":"response.output_text.delta","response_id":"r2","delta":"new answer"}""",
            """{"type":"response.output_text.delta","response_id":"r1","delta":"bye"}""",
            """{"type":"response.output_text.done","response_id":"r1"}""",
            """{"type":"response.output_text.done","response_id":"r2"}""",
        ))
        assertEquals(listOf("old start", "new answer"), observed.filterIsInstance<VolcRealtimeEvent.AssistantTranscript>().map { it.delta })
        assertEquals(1, observed.count { it == VolcRealtimeEvent.AssistantTextEnded })
    }

    @Test fun duplicateStartedFromAnOlderItemCannotReopenItOverCurrentSpeech() = runBlocking {
        val observed = observeFrames(listOf(
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u1"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","delta":"first sentence"}""",
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u2"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u2","delta":"second sentence"}""",
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"u1"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"u2","delta":"second sentence continues"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"u2"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"u1","transcript":"first sentence done"}""",
        ))
        assertEquals(2, observed.count { it == VolcRealtimeEvent.UserSpeaking })
        assertEquals(listOf(true, false), observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().filter { it.isFinal }.map { it.isCurrentTurn })
    }

    @Test fun anonymousRepeatedTurnsAndEmptyRecognitionRemainCompatible() = runBlocking {
        val observed = observeFrames(listOf(
            """{"type":"conversation.item.input_audio_transcription.started"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","delta":"Hello"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","text":"Hello"}""",
            """{"type":"conversation.item.input_audio_transcription.started"}""",
            """{"type":"conversation.item.input_audio_transcription.failed"}""",
            """{"type":"conversation.item.input_audio_transcription.started"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","text":" "}""",
            """{"type":"conversation.item.input_audio_transcription.started"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","delta":"Hello"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","text":"Hello"}""",
            """{"type":"response.output_audio.started"}""",
            """{"type":"response.output_audio.delta","delta":"AQI="}""",
        ))
        val finals = observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().filter { it.isFinal }
        assertEquals(listOf("Hello", "Hello"), finals.map { it.text })
        assertTrue(finals.all { it.isCurrentTurn })
        assertEquals(1, observed.count { it == VolcRealtimeEvent.UserTranscriptionFailed })
        assertEquals(1, observed.count { it == VolcRealtimeEvent.UserTranscriptionEmpty })
        assertArrayEquals(byteArrayOf(1, 2), observed.filterIsInstance<VolcRealtimeEvent.Audio>().single().pcm)
    }

    @Test fun firstNewIdentifiedDeltaAdoptsAnonymousSpeechButParkedItemsCannot() = runBlocking {
        val observed = observeFrames(listOf(
            """{"type":"conversation.item.input_audio_transcription.started","item_id":"old"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"old","delta":"old question"}""",
            """{"type":"conversation.item.input_audio_transcription.started"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"old","delta":"old suffix"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","delta":"current prefix"}""",
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"new","delta":"current prefix current suffix"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"old","text":"old question done"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"new"}""",
        ))
        val finals = observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().filter { it.isFinal }
        assertEquals(listOf("old question done", "current prefix current suffix"), finals.map { it.text })
        assertEquals(listOf(false, true), finals.map { it.isCurrentTurn })
        assertFalse(observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().any { !it.isFinal && it.text.contains("old suffix") })
        assertEquals(1, observed.count { it == VolcRealtimeEvent.UserSpeechEnded })
    }

    @Test fun authorizationCannotSkipAnOlderUnfinishedRestriction() = runBlocking {
        for (identified in listOf(true, false)) for (hasPartial in listOf(true, false)) {
            val id = if (identified) ",\"item_id\":\"restriction\"" else ""
            val frames = mutableListOf("""{"type":"conversation.item.input_audio_transcription.started"$id}""")
            if (hasPartial) frames += """{"type":"conversation.item.input_audio_transcription.delta"$id,"delta":"Do not agree to any paid items"}"""
            frames += """{"type":"conversation.item.input_audio_transcription.started","item_id":"authorization"}"""
            frames += """{"type":"conversation.item.input_audio_transcription.completed","item_id":"authorization","text":"I'm done, go ahead and call"}"""
            val observed = observeFrames(frames)
            val authorization = observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().single { it.isFinal }
            val conversation = com.ganguydhrubo.aira.calls.briefing.VoiceBriefingConversation(
                CallTaskBrief(goal = "ask about the service price"),
            )
            assertTrue("Unfinished restriction must prevent dialing; identified=$identified partial=$hasPartial",
                runCatching { conversation.accept(authorization) }.isFailure)
        }
    }

    @Test fun finalizedOrEmptyEarlierTurnDoesNotBlockLaterAuthorization() = runBlocking {
        for (text in listOf("Do not agree to any paid items", "")) {
            val observed = observeFrames(listOf(
                """{"type":"conversation.item.input_audio_transcription.started","item_id":"restriction"}""",
                """{"type":"conversation.item.input_audio_transcription.completed","item_id":"restriction","text":"$text"}""",
                """{"type":"conversation.item.input_audio_transcription.started","item_id":"authorization"}""",
                """{"type":"conversation.item.input_audio_transcription.completed","item_id":"authorization","text":"I'm done, go ahead and call"}""",
            ))
            val authorization = observed.filterIsInstance<VolcRealtimeEvent.UserTranscript>().last()
            assertFalse(authorization.hasUnresolvedPriorTurn)
            val conversation = com.ganguydhrubo.aira.calls.briefing.VoiceBriefingConversation(CallTaskBrief(goal = "ask about the service price"))
            assertNotNull(conversation.accept(authorization))
        }
    }

    private suspend fun observeFrames(frames: List<String>): List<VolcRealtimeEvent> {
        var result = emptyList<VolcRealtimeEvent>()
        withServer { server, http ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    when (Json.parseToJsonElement(text).jsonObject.type) {
                        "session.create" -> {
                            webSocket.send("""{"type":"session.created"}""")
                            frames.forEach { webSocket.send(it) }
                            webSocket.send("""{"type":"input_audio_buffer.committed"}""")
                        }
                        "session.close" -> webSocket.send("""{"type":"session.closed"}""")
                    }
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
            }))
            val session = transport(server, http).connect(VolcRealtimeCredentials(apiKey = "test-key"))
            try {
                result = withTimeout(3_000) { session.events.takeWhile { it != VolcRealtimeEvent.InputAudioCommitted }.toList() }
            } finally {
                session.close()
                withTimeout(3_000) { session.awaitClosed() }
            }
        }
        return result
    }

    private fun transport(
        server: MockWebServer,
        http: OkHttpClient,
        connectTimeoutMs: Long = 3_000,
        closeTimeoutMs: Long = 3_000,
    ) = VolcRealtimeClient(http, server.url("/api/v3/duplex/realtime/dialogue").toString(), connectTimeoutMs, closeTimeoutMs)

    private suspend fun withServer(block: suspend (MockWebServer, OkHttpClient) -> Unit) {
        val server = MockWebServer()
        val http = OkHttpClient()
        try {
            block(server, http)
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            server.shutdown()
        }
    }
}
