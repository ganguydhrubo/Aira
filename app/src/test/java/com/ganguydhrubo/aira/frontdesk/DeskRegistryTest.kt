package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.frontdesk.DeskReport
import com.ganguydhrubo.aira.core.frontdesk.DeskSink
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPort
import com.ganguydhrubo.aira.core.frontdesk.DeskTools
import com.ganguydhrubo.aira.core.frontdesk.DispatchOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeskRegistryTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakePort : DeskTaskPort {
        val states = HashMap<String, MutableStateFlow<TaskState>>()
        override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome {
            states["new"] = MutableStateFlow(TaskState.Running(1, "Starting"))
            return DispatchOutcome.Started("new")
        }
        override fun state(taskId: String): StateFlow<TaskState>? = states[taskId]
        override fun queuePosition(taskId: String): Int? = null
        override fun steer(taskId: String, words: String) = false
        override fun answer(taskId: String, words: String) = false
        override fun cancel(taskId: String) = false
    }

    private object NoSink : DeskSink {
        override suspend fun record(conversationId: String, report: DeskReport) {}
    }

    @Test fun registryRestoresFromTurns() {
        val store = ConversationStore(tmp.newFolder())
        store.append("p", Turn("Check the weather for me", "OK, I will have it handled", "desk", deskTasks = listOf("c1")))
        store.append("c1", Turn("Check tomorrow's weather in Shanghai", "Sunny", "succeeded"))
        store.setDeskParent("c1", "p")
        val port = FakePort().apply { states["c1"] = MutableStateFlow(TaskState.Succeeded("Sunny")) }
        val registry = DeskRegistry(store, port, NoSink, { null })

        val desk = registry.desk("p")
        assertSame(desk, registry.desk("p"))
        val view = desk.active.value.single()
        assertEquals("c1", view.taskId)
        assertEquals("Check tomorrow's weather in Shanghai", view.title)
        assertEquals(DeskTaskPhase.Done, view.state)
    }

    @Test fun executorDispatchIsTrackedByTheDesk() = runBlocking {
        val store = ConversationStore(tmp.newFolder())
        val registry = DeskRegistry(store, FakePort(), NoSink, { null })
        val result = registry.executor("p", AnyWords).execute(DeskTools.DISPATCH, buildJsonObject { put("words", "check the weather") })
        assertEquals("started", result["status"].toString().trim('"'))
        assertEquals(listOf("new"), registry.desk("p").active.value.map { it.taskId })
    }

    @Test fun backgroundCarriesBoardAndMemory() = runBlocking {
        val store = ConversationStore(tmp.newFolder())
        val registry = DeskRegistry(store, FakePort(), NoSink, { "- Likes a window seat" })
        registry.executor("p", AnyWords).execute(DeskTools.DISPATCH, buildJsonObject { put("words", "book a ticket") })
        val text = registry.background("p").render("book a ticket")!!
        assertTrue(text.contains("book a ticket"))
        assertTrue(text.contains("Likes a window seat"))
    }

    // After a conversation is deleted its front desk is closed too, and the same id coming again gets a new front desk.
    @Test fun deletedConversationDropsItsDesk() {
        val store = ConversationStore(tmp.newFolder())
        val registry = DeskRegistry(store, FakePort(), NoSink, { null })
        val desk = registry.desk("p")
        store.append("p", Turn("Are you there?", "Yes", "desk"))
        registry.forget("p")
        assertNotSame(desk, registry.desk("p"))
    }
}
