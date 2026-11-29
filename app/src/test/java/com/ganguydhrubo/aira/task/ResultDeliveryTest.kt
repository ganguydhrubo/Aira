package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.chat.SharedFile
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.run.Channel
import com.ganguydhrubo.aira.core.run.ChannelInputSink
import com.ganguydhrubo.aira.core.run.ChannelPeer
import com.ganguydhrubo.aira.core.run.Delivery
import com.ganguydhrubo.aira.core.run.DeliveryState
import com.ganguydhrubo.aira.core.run.Outbox
import com.ganguydhrubo.aira.core.run.SendOutcome
import com.ganguydhrubo.aira.i18n.PlainTexts
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ResultDeliveryTest {
    @get:Rule val texts = PlainTexts()
    private val peer = ChannelPeer("relaychat", "owner", "thread")
    private val result = Delivery.Result("result:run", "thread", "Done")
    private fun file(name: String, id: Int) = SharedFile(name, 12L, "Download/Aira/$name", "content://downloads/$id", "a".repeat(64))

    private class RecordingChannel(override val supportsImages: Boolean = true, val outcome: (Delivery) -> SendOutcome = { SendOutcome.Delivered }) : Channel {
        override val id = "relaychat"
        override val confirms = false
        val sent = mutableListOf<Delivery>()
        override fun start(sink: ChannelInputSink) = AutoCloseable {}
        override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome { sent += delivery; return outcome(delivery) }
    }

    @Test fun recordsAllPartsBeforeSendingAndOnlyIncludesExportedImages() = runTest {
        val outbox = Outbox()
        val channel = RecordingChannel { assertEquals(3, outbox.records().size); SendOutcome.Delivered }
        val image = file("screen.png", 1)
        ResultDelivery.prepare(outbox, channel, peer, result, listOf(image, file("table.csv", 3), file("photo.JPG", 2), image))
        assertTrue(channel.sent.isEmpty())
        assertEquals(DeliveryState.Delivered, ResultDelivery.send(outbox, channel, peer, result))
        assertEquals(listOf("result:run", "result:run:image:0", "result:run:image:1"), channel.sent.map { it.id })
        assertEquals(image.uri, (channel.sent[1] as Delivery.Image).uri)
        assertEquals(image.sha256, (channel.sent[1] as Delivery.Image).sha256)
    }

    @Test fun scheduledFailureStreakIsSavedBeforeSending() = runTest {
        val outbox = Outbox()
        val channel = RecordingChannel()
        val failure = TaskState.Failed("The web page did not open", FailKind.Environment)
        val result = TaskService.resultDelivery("result:plan", peer.threadId, failure, failureStreak = 3)

        ResultDelivery.prepare(outbox, channel, peer, result, emptyList())
        val saved = outbox.pendingRecovery().single().delivery as Delivery.Result
        assertEquals("Scheduled task failed 3 times in a row", saved.title)
        assertEquals("The web page did not open\nYou can pause or change this plan on the Scheduled tasks page.", saved.text)
        assertEquals(DeliveryState.Delivered, ResultDelivery.send(outbox, channel, peer, result))
        assertEquals(listOf(saved), channel.sent)
    }

    @Test fun uncertainImageDoesNotResendSuccessfulTextOrImages() = runTest {
        val outbox = Outbox()
        val channel = RecordingChannel { if (it.id.endsWith(":image:1")) SendOutcome.Uncertain else SendOutcome.Delivered }
        ResultDelivery.prepare(outbox, channel, peer, result, listOf(file("one.png", 1), file("two.jpg", 2)))
        assertEquals(DeliveryState.Uncertain, ResultDelivery.send(outbox, channel, peer, result))
        assertEquals(DeliveryState.Delivered, outbox.get(result.id)?.state)
        assertEquals(DeliveryState.Uncertain, outbox.get("result:run:image:1")?.state)
        assertEquals("uncertain:result:run", channel.sent.last().id)
        val sent = channel.sent.toList()
        assertEquals(DeliveryState.Uncertain, ResultDelivery.send(outbox, channel, peer, result))
        assertEquals(sent, channel.sent)
    }

    @Test fun definiteImageFailureGetsOneRecordedNotice() = runTest {
        val outbox = Outbox()
        val channel = RecordingChannel { if (it is Delivery.Image) SendOutcome.Failed else SendOutcome.Delivered }
        ResultDelivery.prepare(outbox, channel, peer, result, listOf(file("one.png", 1)))
        assertEquals(DeliveryState.Failed, ResultDelivery.send(outbox, channel, peer, result))
        ResultDelivery.send(outbox, channel, peer, result)
        assertEquals(listOf(result.id, "result:run:image:0", "failed:result:run"), channel.sent.map { it.id })
    }

    @Test fun textOnlyChannelsDoNotReceiveImageDeliveries() = runTest {
        val outbox = Outbox()
        val channel = RecordingChannel(supportsImages = false)
        ResultDelivery.prepare(outbox, channel, peer, result, listOf(file("one.png", 1)))
        assertEquals(DeliveryState.Delivered, ResultDelivery.send(outbox, channel, peer, result))
        assertEquals(listOf(result), channel.sent)
    }
}
