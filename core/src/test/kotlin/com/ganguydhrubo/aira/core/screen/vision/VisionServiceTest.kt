package com.ganguydhrubo.aira.core.screen.vision

import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.StopReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

class VisionServiceTest {
    @Test fun groundingTrustBelongsToTheModelThatAnswered() = runTest {
        val reply = ModelReply(listOf(Part.Text("answer")), StopReason.EndTurn, null)
        val primary = FakeModel(reply, groundingVerified = false)
        val backup = FakeModel(reply, groundingVerified = true)
        val unused = VisionService(primary, ops, listOf(backup))
        assertFalse(unused.groundingVerified)
        assertFalse(unused.askWithGrounding("s", "question", emptyList()).groundingVerified)
        assertTrue(backup.requests.isEmpty())

        val failedPrimary = FakeModel(ModelError.Auth(), groundingVerified = true)
        val unverifiedBackup = FakeModel(reply, groundingVerified = false)
        assertFalse(VisionService(failedPrimary, ops, listOf(unverifiedBackup))
            .askWithGrounding("s", "question", emptyList()).groundingVerified)

        val unverifiedPrimary = FakeModel(ModelError.Auth(), groundingVerified = false)
        val verifiedBackup = FakeModel(reply, groundingVerified = true)
        assertTrue(VisionService(unverifiedPrimary, ops, listOf(verifiedBackup))
            .askWithGrounding("s", "question", emptyList()).groundingVerified)
    }

    private val ops = JvmTestImageOps
    private val big = ops.encode(2000, 1000) { x, _ -> if (x < 1000) 0 else 200 }
    private val small = ops.encode(10, 10) { _, _ -> 128 }

    @Test fun sendsImagesWithoutTools() = runTest {
        val m = FakeModel(ModelReply(listOf(Part.Text("Saw "), Part.Text("button")), StopReason.EndTurn, null))
        val answer = VisionService(m, ops).ask("SYS", "What is this", listOf(big, small))
        assertEquals("Saw button", answer)
        assertEquals("SYS", m.system)
        assertEquals(listOf(emptyList<String>()), m.offeredTools)
        val msg = m.requests.single().single()
        assertEquals(Role.User, msg.role)
        assertEquals(Part.Text("What is this"), msg.parts[0])
        val imgs = msg.parts.drop(1).map { it as Part.Image }
        assertEquals(2, imgs.size)
        assertTrue(imgs.all { it.mime == "image/jpeg" })
        // A large picture is shrunk by its long side to 1280 before being sent
        assertEquals(1280 to 640, ops.size(Base64.getDecoder().decode(imgs[0].pngBase64)))
        assertEquals(10 to 10, ops.size(Base64.getDecoder().decode(imgs[1].pngBase64)))
    }

    @Test fun propagatesModelError() = runTest {
        val m = FakeModel(ModelError.RateLimited(null))
        try {
            VisionService(m, ops).ask("SYS", "look", listOf(small))
            fail("expected ModelError")
        } catch (e: ModelError.RateLimited) {
        }
    }

    @Test fun fallsBackToNextVisionModelOnModelError() = runTest {
        val primary = FakeModel(ModelError.RateLimited(null))
        val backup = FakeModel(ModelReply(listOf(Part.Text("Fallback result")), StopReason.EndTurn, null))
        var switched = false
        val service = VisionService(
            model = primary,
            ops = ops,
            fallbacks = listOf(backup),
            onModelSwitch = { _, _, err ->
                switched = true
                assertTrue(err is ModelError.RateLimited)
            }
        )
        val result = service.ask("SYS", "look", listOf(small))
        assertEquals("Fallback result", result)
        assertTrue(switched)
    }

    @Test fun blankReplyIsBadResponse() = runTest {
        val m = FakeModel(ModelReply(listOf(Part.Text("  ")), StopReason.EndTurn, null))
        try {
            VisionService(m, ops).ask("SYS", "look", listOf(small))
            fail("expected ModelError")
        } catch (e: ModelError.BadResponse) {
        }
    }

    @Test fun hammingCountsDifferingBits() {
        assertEquals(0, hamming(0x5L, 0x5L))
        assertEquals(2, hamming(0b1010L, 0b0110L))
        assertEquals(64, hamming(0L, -1L))
    }
}
