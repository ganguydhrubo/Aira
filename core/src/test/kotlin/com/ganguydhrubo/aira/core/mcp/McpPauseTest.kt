package com.ganguydhrubo.aira.core.mcp

import com.ganguydhrubo.aira.core.calls.PhoneCallPort
import com.ganguydhrubo.aira.core.calls.PhoneCallTask
import com.ganguydhrubo.aira.core.device.CredentialKind
import com.ganguydhrubo.aira.core.device.DeviceAccess
import com.ganguydhrubo.aira.core.device.DeviceAccessPort
import com.ganguydhrubo.aira.core.device.DeviceAccessStore
import com.ganguydhrubo.aira.core.device.DeviceCredential
import com.ganguydhrubo.aira.core.device.DeviceState
import com.ganguydhrubo.aira.core.remote.HttpRequest
import com.ganguydhrubo.aira.core.remote.RemoteEndpoints
import com.ganguydhrubo.aira.core.remote.RemoteTaskError
import com.ganguydhrubo.aira.core.remote.RemoteTaskService
import com.ganguydhrubo.aira.core.run.PauseFlag
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress

/** When Aira is paused, on the computer side: the tools that act on the phone all return the same UNAVAILABLE sentence, and reading state and hanging up go on as usual. */
class McpPauseTest {
    private var paused = true
    private val writes = mutableListOf<String>()
    private val calls = object : PhoneCallPort {
        override suspend fun state() = buildJsonObject { put("phase", "ringing"); put("call_id", "c1") }
        override suspend fun dial(number: String, simId: String?, task: PhoneCallTask?, ownerConversationId: String?): JsonObject {
            writes += "dial"; return buildJsonObject { put("ok", true) }
        }
        override suspend fun answer(callId: String): JsonObject { writes += "answer"; return buildJsonObject { put("ok", true) } }
        override suspend fun hangup(callId: String): JsonObject { writes += "hangup"; return buildJsonObject { put("ok", true) } }
        override suspend fun takeover(): JsonObject { writes += "takeover"; return buildJsonObject { put("ok", true) } }
    }
    private val store = object : DeviceAccessStore {
        override val enabled = true
        override val credentialConfigured = false
        override val attemptBlocked = false
        override fun credential(): DeviceCredential? = null
        override fun beginAttempt(credential: DeviceCredential) = false
        override fun completeAttempt(credential: DeviceCredential) = Unit
    }
    private val device = object : DeviceAccessPort {
        override suspend fun state() = DeviceState(true, false, false, false, true, true)
        override suspend fun wake(): Boolean { writes += "wake"; return true }
        override suspend fun dismiss(): Boolean { writes += "dismiss"; return true }
        override suspend fun credentialReady(kind: CredentialKind) = false
        override suspend fun enter(credential: DeviceCredential): Boolean { writes += "enter"; return false }
    }
    private val endpoints = RemoteEndpoints(
        FakeRemoteTasks(), "test", device = DeviceAccess(device, store), calls = calls, paused = PauseFlag { paused },
    )

    private fun call(name: String, args: String = "{}"): String {
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$args}}"""
        val req = HttpRequest("POST", "/mcp", mapOf("content-type" to "application/json"), body.toByteArray(), InetAddress.getLoopbackAddress())
        return endpoints.handle(req).body.toString(Charsets.UTF_8)
    }

    @Test fun phoneActingToolsAreRefusedWithThePausedMessageWhilePaused() {
        for ((name, args) in listOf(
            McpCallTools.DIAL to """{"number":"13800000000"}""",
            McpCallTools.ANSWER to """{"call_id":"c1"}""",
            McpDeviceTools.WAKE to "{}",
            McpDeviceTools.UNLOCK to "{}",
        )) {
            val out = call(name, args)
            assertTrue("$name: $out", out.contains(PauseFlag.REMOTE_MESSAGE))
        }
        assertTrue(writes.isEmpty())
        // Reading state, hanging up and handing the earpiece back are not new work: they go on as usual
        assertFalse(call(McpCallTools.STATE).contains(PauseFlag.REMOTE_MESSAGE))
        assertFalse(call(McpDeviceTools.STATE).contains(PauseFlag.REMOTE_MESSAGE))
        assertFalse(call(McpCallTools.HANGUP, """{"call_id":"c1"}""").contains(PauseFlag.REMOTE_MESSAGE))
        assertEquals(listOf("hangup"), writes)

        paused = false
        assertFalse(call(McpCallTools.DIAL, """{"number":"13800000000"}""").contains(PauseFlag.REMOTE_MESSAGE))
        assertTrue("dial" in writes)
    }

    @Test fun answerAndSteerAreRefusedAsUnavailableWhilePaused() {
        val service = RemoteTaskService(FakeRemoteTasks(), paused = PauseFlag { true })
        for (action in listOf<() -> Unit>({ service.answer("t", "yes") }, { service.steer("t", "more") })) {
            try { action(); fail("expected paused") } catch (e: RemoteTaskError) {
                assertEquals(RemoteTaskError.Code.UNAVAILABLE, e.code)
                assertEquals(PauseFlag.REMOTE_MESSAGE, e.message)
            }
        }
    }
}
