package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.run.Attendance
import com.ganguydhrubo.aira.core.run.ChannelPeer
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.run.RunProvenance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class FileFollowUpStoreTest {
    private fun item(id: String, conversation: String = "c", text: String = id,
        source: QueuedSource = QueuedSource.Explicit) = QueuedFollowUp(id, conversation, text, 1L, source)

    @Test fun saveAndReloadKeepsOrderTextAndSource() {
        val dir = Files.createTempDirectory("aira-followups").toFile()
        try {
            val file = dir.resolve("followups.json")
            val queue = FollowUpQueue(FileFollowUpQueueStore(file))
            queue.add(item("a1", "a", "First"))
            queue.add(item("b1", "b", "Second", QueuedSource.Fallback))
            queue.add(item("a2", "a", "Third"))
            val reopened = FollowUpQueue(FileFollowUpQueueStore(file))
            assertEquals(listOf("a1", "b1", "a2"), reopened.changes.value.map { it.id })
            assertEquals(listOf("First", "Second", "Third"), reopened.changes.value.map { it.text })
            assertEquals(QueuedSource.Fallback, reopened.changes.value[1].source)
            assertEquals(1L, reopened.changes.value[0].createdAt)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun channelFollowUpKeepsItsIdentityAndUnlockPolicyAfterReload() {
        val dir = Files.createTempDirectory("aira-followups").toFile()
        try {
            val file = dir.resolve("followups.json")
            val peer = ChannelPeer("telegram", "owner", "thread")
            val item = QueuedFollowUp(
                "message-2", "thread", "Second item", 2L, QueuedSource.Fallback,
                provenance = RunProvenance(RunOrigin.Channel, Attendance.Reachable),
                channelPeer = peer, channelMessageId = "message-2",
            )
            assertTrue(FollowUpQueue(FileFollowUpQueueStore(file)).add(item))

            val restored = FollowUpQueue(FileFollowUpQueueStore(file)).changes.value.single()

            assertEquals(item, restored)
            // Channel tasks never get unattended unlock, before or after a reload.
            assertNull(taskUnlockAuthorization(restored.provenance.origin, restored.channelPeer, localUnlockEnabled = { true }))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun claimedIsNotPersistedSoACrashRequeuesIt() {
        val dir = Files.createTempDirectory("aira-followups").toFile()
        try {
            val file = dir.resolve("followups.json")
            val queue = FollowUpQueue(FileFollowUpQueueStore(file))
            queue.add(item("a1", text = "Do not lose"))
            assertEquals(1, queue.claimNext({ true }).size)
            assertEquals(1, queue.changes.value.count { it.claimed })
            // The process is killed at this moment: after reopening, this item is still pending and does not disappear silently
            val reopened = FollowUpQueue(FileFollowUpQueueStore(file))
            assertEquals(listOf("a1"), reopened.changes.value.map { it.id })
            assertFalse(reopened.changes.value.single().claimed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun corruptFileIsPreservedAndQueueStartsEmpty() {
        val dir = Files.createTempDirectory("aira-followups").toFile()
        try {
            val file = dir.resolve("followups.json")
            file.writeText("not json")
            val queue = FollowUpQueue(FileFollowUpQueueStore(file))
            assertTrue(queue.changes.value.isEmpty())
            // The original file is moved aside to .corrupt-* and kept, not overwritten by an empty queue
            assertFalse(file.exists())
            assertTrue(dir.listFiles().orEmpty().any { it.name.startsWith("followups.json.corrupt-") })
            // After that, writing works as usual
            queue.add(item("a1"))
            assertEquals(listOf("a1"), FollowUpQueue(FileFollowUpQueueStore(file)).changes.value.map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun dropConversationPersists() {
        val dir = Files.createTempDirectory("aira-followups").toFile()
        try {
            val file = dir.resolve("followups.json")
            val queue = FollowUpQueue(FileFollowUpQueueStore(file))
            queue.add(item("a1", "a"))
            queue.add(item("b1", "b"))
            queue.dropConversation("a")
            assertEquals(listOf("b1"), FollowUpQueue(FileFollowUpQueueStore(file)).changes.value.map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }
}
