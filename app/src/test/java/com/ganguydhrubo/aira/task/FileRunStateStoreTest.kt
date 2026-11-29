package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.run.RunId
import com.ganguydhrubo.aira.core.run.ChannelPeer
import com.ganguydhrubo.aira.core.run.RunPhase
import com.ganguydhrubo.aira.core.run.StoredRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.nio.file.Files

class FileRunStateStoreTest {
    @Test fun savedReplyAndUnfinishedMarkerSurviveReopen() {
        val dir = Files.createTempDirectory("aira-run-store").toFile()
        try {
            val file = dir.resolve("runs.json")
            val first = FileRunStateStore(file)
            first.save(StoredRun(RunId("run-1"), "thread-1", "Original task wording", RunPhase.Aftercare,
                reply = "Original answer", deliveryId = "delivery-1", roundInProgress = true,
                triggerWindowKey = "plan:1000", runSucceeded = false,
                channelPeer = ChannelPeer("relaychat", "owner", "thread-1"), channelMessageId = "message-1",
                userText = "Will it rain tomorrow?", followUpId = "followup-1", recordId = "20261107-010203-abc123"))
            val reopened = FileRunStateStore(file)
            assertEquals("Original answer", reopened.get(RunId("run-1"))?.reply)
            assertEquals("delivery-1", reopened.get(RunId("run-1"))?.deliveryId)
            assertEquals("plan:1000", reopened.get(RunId("run-1"))?.triggerWindowKey)
            assertEquals(false, reopened.get(RunId("run-1"))?.runSucceeded)
            assertEquals(ChannelPeer("relaychat", "owner", "thread-1"), reopened.get(RunId("run-1"))?.channelPeer)
            assertEquals("message-1", reopened.get(RunId("run-1"))?.channelMessageId)
            assertEquals("Will it rain tomorrow?", reopened.get(RunId("run-1"))?.userText)
            assertEquals("followup-1", reopened.get(RunId("run-1"))?.followUpId)
            assertEquals("20261107-010203-abc123", reopened.get(RunId("run-1"))?.recordId)
            assertEquals(1, reopened.interruptUnfinished().size)
            assertEquals(RunPhase.Interrupted, FileRunStateStore(file).get(RunId("run-1"))?.phase)
            // The ledger records only phase and delivery: it does not store the context sent to the model (images, raw arguments and keys are never written to disk)
            assertFalse(file.readText().contains("\"context\""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun oldFileWithContextSnapshotStillLoadsAndDropsIt() {
        val dir = Files.createTempDirectory("aira-run-store").toFile()
        try {
            val file = dir.resolve("runs.json")
            file.writeText("""[{"id":"run-1","threadId":"t","goal":"g","phase":"running","roundInProgress":true,""" +
                """"context":{"messages":[],"summary":null,"userOriginals":[],"atMs":1}}]""")
            val store = FileRunStateStore(file)
            assertEquals(true, store.get(RunId("run-1"))?.roundInProgress)
            assertEquals(null, store.get(RunId("run-1"))?.userText)
            store.save(store.get(RunId("run-1"))!!.copy(phase = RunPhase.Ended))
            assertFalse(file.readText().contains("\"context\""))
        } finally {
            dir.deleteRecursively()
        }
    }
}
