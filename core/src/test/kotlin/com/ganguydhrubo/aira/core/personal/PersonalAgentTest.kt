package com.ganguydhrubo.aira.core.personal

import com.ganguydhrubo.aira.core.model.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PersonalAgentTest {
    private class Store(initial: PersonalState = PersonalState()) : PersonalStore {
        override val state = MutableStateFlow(initial)
        override fun update(change: (PersonalState) -> PersonalState) { state.value = change(state.value) }
    }
    private class Actions : PersonalActions {
        val started = mutableListOf<Pair<String, String>>()
        val revised = mutableListOf<Pair<String, String>>()
        override fun start(conversationId: String, goal: String) { started += conversationId to goal }
        override fun revise(conversationId: String, instruction: String): String { revised += conversationId to instruction; return "Added" }
        override fun cancel(conversationId: String) = "Stop requested"
        override fun remember(text: String, quote: String) = "Remembered"
        override fun memory() = ""
    }
    private class Model(contextTokens: Int = 128_000, val block: suspend (List<Message>) -> ModelReply) : ChatModel {
        override val capabilities = Capabilities(true, false, contextTokens, false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) = block(messages)
    }
    private fun text(value: String) = ModelReply(listOf(Part.Text(value)), StopReason.EndTurn, null)
    private fun call(id: String, name: String, args: String) = ModelReply(listOf(Part.ToolCall(id, name, args)), StopReason.ToolUse, null)
    private fun flatten(messages: List<Message>) = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }

    @Test fun chatDoesNotCreateWorkAndLaterTurnReceivesHistory() = runTest {
        val store = Store()
        val actions = Actions()
        val histories = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model { histories += flatten(it); text("Go on") } }, actions)
        agent.send("Yesterday I wanted to build a personal assistant")
        runCurrent()
        agent.send("Continue yesterday's idea")
        runCurrent()
        assertTrue(actions.started.isEmpty())
        assertEquals(2, histories.size)
        assertTrue(histories.last().contains("Yesterday I wanted to build a personal assistant"))
        assertEquals(2, store.state.value.messages.count { it.role == "assistant" })
        assertTrue(store.state.value.messages.none { it.systemType != null })
    }

    @Test fun replyMetadataIsKeptOutOfConversationText() = runTest {
        val prefix = "[Sent at: 2026-11-05T05:30:00+08:00[Asia/Shanghai]]\nTask accepted [task-id]:\n"
        val previous = PersonalMessage("previous", "assistant", prefix + "Last time I found two articles.", 1L)
        val receipt = PersonalMessage("receipt", "task", "Organise a reading list", 2L, "task-id")
        val store = Store(PersonalState(messages = listOf(previous, receipt)))
        val agent = PersonalAgent(store, backgroundScope, { Model { history ->
            assertEquals("Last time I found two articles.\nContinue", flatten(history))
            text(prefix + "Now I found a third article.")
        } }, Actions())
        agent.send("Continue")
        runCurrent()
        assertEquals("Last time I found two articles.", previous.conversationText())
        assertEquals("Now I found a third article.", store.state.value.messages.last().text)
        assertEquals("The user wrote the words Task accepted", previous.copy(role = "user", text = "The user wrote the words Task accepted").conversationText())
    }

    @Test fun delegatedTaskDoesNotBlockAnotherChatAndResultIsDeliveredOnce() = runTest {
        val store = Store()
        val actions = Actions()
        var invocation = 0
        val model = Model {
            when (invocation++) {
                0 -> call("c1", "delegate_task", """{"title":"Organise material","goal":"Find open-source personal assistant projects"}""")
                1 -> text("The task has been accepted, you can keep chatting.")
                else -> text("Let's talk about your new idea.")
            }
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, actions)
        agent.send("Help me find a few open-source personal assistant projects"); runCurrent()
        val task = store.state.value.tasks.single()
        assertEquals(1, actions.started.size)
        agent.send("By the way, I want to talk about my recent confusion"); runCurrent()
        assertEquals(1, actions.started.size)
        assertTrue(store.state.value.messages.last().text.contains("new idea"))
        agent.updateTask(task.id, "completed", result = "Found two projects")
        agent.updateTask(task.id, "completed", result = "Found two projects")
        assertEquals(1, store.state.value.messages.count { it.role == "assistant" && it.taskId == task.id })
        assertFalse(store.state.value.messages.single { it.role == "assistant" && it.taskId == task.id }.systemType != null)
        assertTrue(store.state.value.tasks.single().delivered)
    }

    @Test fun explicitAmendmentTargetsOwnedTaskWithoutCreatingNewOne() = runTest {
        val task = PersonalTask("owned", "thread", "Material", "Look up material", "user", 1L, status = "running", detail = "Waiting to start", detailSystemType = "waiting")
        val store = Store(PersonalState(tasks = listOf(task)))
        val actions = Actions()
        var invocation = 0
        val agent = PersonalAgent(store, backgroundScope, { Model {
            if (invocation++ == 0) call("c1", "revise_task", """{"task_id":"owned","instruction":"Open-source projects only"}""") else text("Scope updated")
        } }, actions)
        agent.send("Only look at open-source projects in the material from just now"); runCurrent()
        assertEquals(listOf("thread" to "Open-source projects only"), actions.revised)
        assertTrue(actions.started.isEmpty())
        assertEquals(1, store.state.value.tasks.size)
        assertEquals("task_amendment", store.state.value.tasks.single().detailSystemType)
        assertEquals("Amendment: Open-source projects only", store.state.value.tasks.single().detail)
    }

    @Test fun duplicateDelegationInOneTurnCannotLaunchWorkTwice() = runTest {
        val store = Store()
        val actions = Actions()
        var invocation = 0
        val agent = PersonalAgent(store, backgroundScope, { Model {
            if (invocation++ < 2) call("c" + invocation, "delegate_task", """{"title":"Material","goal":"Look up material"}""")
            else text("Accepted")
        } }, actions)
        agent.send("Help me look up material"); runCurrent()
        assertEquals(1, actions.started.size)
        assertEquals(1, store.state.value.tasks.size)
    }

    @Test fun invalidTaskIdCannotModifyAnotherConversation() = runTest {
        val actions = Actions()
        var invocation = 0
        val agent = PersonalAgent(Store(), backgroundScope, { Model {
            if (invocation++ == 0) call("c1", "revise_task", """{"task_id":"other","instruction":"Change it a bit"}""") else text("Cannot find this task")
        } }, actions)
        agent.send("Change the task"); runCurrent()
        assertTrue(actions.revised.isEmpty())
    }

    @Test fun messageArrivingDuringReplyIsHandledOnNextTurn() = runTest {
        val store = Store()
        val release = CompletableDeferred<Unit>()
        var invocation = 0
        val histories = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model {
            histories += flatten(it)
            if (invocation++ == 0) release.await()
            text("Reply" + invocation)
        } }, Actions())
        agent.send("First sentence"); runCurrent()
        agent.send("Second sentence"); runCurrent()
        assertEquals(2, store.state.value.messages.count { it.role == "user" })
        release.complete(Unit); runCurrent()
        assertEquals(2, histories.size)
        assertTrue(histories.last().contains("Second sentence"))
        assertFalse(store.state.value.messages.any { !it.handled })
    }

    @Test fun pendingMessagesBeyondTheHistoryLimitAreSentInOrder() = runTest {
        val sent = List(62) { "queued message $it" }
        assertPendingMessagesReachModel(sent)
    }

    @Test fun pendingMessagesBeyondTheTokenBudgetAreSentInOrder() = runTest {
        val sent = List(3) { "queued message $it " + "x".repeat(8_000) }
        assertPendingMessagesReachModel(sent, contextTokens = 6_000)
    }

    @Test fun oversizedPendingMessageIsLocalizedAndDoesNotBlockNextMessage() = runTest {
        val store = Store()
        val received = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model(6_000) { history ->
            received += flatten(history)
            text("reply")
        } }, Actions())
        agent.send("x".repeat(29_000))
        agent.send("next message")
        runCurrent()

        assertTrue(store.state.value.messages.any { it.error && it.systemType == "context_long" })
        assertTrue(received.any { it.contains("next message") })
        assertFalse(store.state.value.messages.any { it.role == "user" && !it.handled })
    }

    private fun TestScope.assertPendingMessagesReachModel(sent: List<String>, contextTokens: Int = 128_000) {
        val store = Store()
        val received = mutableListOf<String>()
        val model = Model(contextTokens) { history ->
            val pending = store.state.value.messages.filterNot { it.handled }.map { it.text }.toSet()
            received += history.filter { it.role == Role.User }
                .flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }.filter { it in pending }
            text("reply")
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, Actions())
        sent.forEach(agent::send)
        runCurrent()

        assertEquals(sent.size, received.size)
        assertEquals(sent, received)
        assertFalse(store.state.value.messages.any { !it.handled })
    }

    @Test fun restartDoesNotReplayPendingActionsAndRetainsHistory() = runTest {
        val store = Store(PersonalState(messages = listOf(PersonalMessage("pending", "user", "Look up material", 1, handled = false))))
        val actions = Actions()
        PersonalAgent(store, backgroundScope, { error("must not call model on recovery") }, actions)
        runCurrent()
        assertTrue(actions.started.isEmpty())
        assertTrue(store.state.value.messages.first().handled)
        assertTrue(store.state.value.messages.last().error)
        assertTrue(store.state.value.messages.last().systemType != null)
        assertFalse(store.state.value.messages.first().systemType != null)
    }

    @Test fun compactionAdvancesOnlyPastMessagesInTheSummaryRequest() = runTest {
        val messages = List(53) { i ->
            val body = if (i < 2) "entry-$i " + "x".repeat(26_000) else "entry-$i"
            PersonalMessage("old-$i", "user", body, i.toLong())
        }
        val store = Store(PersonalState(messages = messages))
        val inputs = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model { inputs += flatten(it); text("Summary") } }, Actions())
        agent.send("Continue")
        runCurrent()

        assertEquals(1, store.state.value.covered)
        assertTrue(inputs.first().contains(messages[0].text))
        assertFalse(inputs.first().contains("entry-1 "))
        assertEquals(messages, store.state.value.messages.take(messages.size))
    }

    @Test fun oversizedHistoryEntryIsCoveredAfterAllItsPartsAreSummarized() = runTest {
        val marker = "end-of-long-entry"
        val messages = List(53) { i ->
            val body = if (i == 0) "x".repeat(51_000) + marker else "entry-$i"
            PersonalMessage("old-$i", "assistant", body, i.toLong())
        }
        val store = Store(PersonalState(messages = messages))
        val inputs = mutableListOf<String>()
        val agent = PersonalAgent(store, backgroundScope, { Model { inputs += flatten(it); text("Summary") } }, Actions())
        agent.send("Continue")
        runCurrent()

        assertEquals(1, store.state.value.covered)
        assertTrue(inputs.dropLast(1).size > 1)
        assertTrue(inputs.dropLast(1).all { it.length <= 50_000 })
        assertTrue(inputs.dropLast(1).last().contains(marker))
    }

    @Test fun noModelIsAnHonestErrorNotASimulatedReply() = runTest {
        val store = Store()
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.send("Hello"); runCurrent()
        assertTrue(store.state.value.messages.last().error)
        assertTrue(store.state.value.messages.last().text.contains("main model"))
        assertTrue(store.state.value.messages.last().systemType != null)
    }

    @Test fun timeoutProducesPersistedSystemMessage() = runTest {
        val store = Store()
        val agent = PersonalAgent(store, backgroundScope, { Model { awaitCancellation() } }, Actions())
        agent.send("Hello")
        runCurrent()
        advanceTimeBy(150_001)
        runCurrent()
        val message = store.state.value.messages.last()
        assertTrue(message.error)
        assertTrue(message.systemType != null)
        assertTrue(message.text.contains("timed out"))
        val restored = Json.decodeFromString<PersonalState>(Json.encodeToString(store.state.value))
        assertTrue(restored.messages.last().systemType != null)
    }

    @Test fun legacyRecordsAndOrdinaryMessagesAreNotInferredFromText() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = """{"messages":[{"id":"old","role":"assistant","text":"This reply timed out. Existing tasks will not be redone because of it; you can keep sending messages.","at":1,"error":true}]}"""
        val state = json.decodeFromString<PersonalState>(legacy)
        assertFalse(state.messages.single().systemType != null)
        val ordinary = state.messages.single().copy(id = "normal", error = false)
        val system = ordinary.copy(id = "system", systemType = "timeout")
        val restored = json.decodeFromString<PersonalState>(json.encodeToString(state.copy(messages = listOf(ordinary, system))))
        assertFalse(restored.messages[0].systemType != null)
        assertTrue(restored.messages[1].systemType != null)
    }

    @Test fun cancelledTaskCannotLaterDeliverAFakeSuccess() = runTest {
        val task = PersonalTask("owned", "thread", "Material", "Look up material", "user", 1L)
        val store = Store(PersonalState(tasks = listOf(task)))
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.updateTask("owned", "cancelled", result = "Stopped by the user")
        agent.updateTask("owned", "completed", result = "Should not be delivered")
        assertEquals("cancelled", store.state.value.tasks.single().status)
        assertEquals(listOf("Stopped by the user"), store.state.value.messages.map { it.text })
    }

    @Test fun longConversationCreatesCheckpointWithoutDeletingOriginals() = runTest {
        val original = (1..56).map { PersonalMessage("old-" + it, if (it % 2 == 0) "assistant" else "user", "Original words" + it, it.toLong()) }
        val store = Store(PersonalState(messages = original))
        var summaries = 0
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 128_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (tools.isEmpty()) { summaries++; return text("The user is exploring a long-term personal assistant and has not yet authorised any action.") }
                return text("Let's carry on")
            }
        }
        val agent = PersonalAgent(store, backgroundScope, { model }, Actions())
        agent.send("Continue the earlier idea"); runCurrent()
        assertEquals(1, summaries)
        assertTrue(store.state.value.covered > 0)
        assertTrue(store.state.value.summary.contains("not yet authorised"))
        assertEquals(original, store.state.value.messages.take(56))
    }

    @Test fun legacyCancelledPlaceholderReceivesLateSummary() = runTest {
        val legacy = """{"tasks":[{"id":"owned","conversationId":"thread","title":"Material","goal":"Look up material","sourceId":"user","at":1,"status":"cancelled","result":"Cancelled","delivered":true}],"messages":[{"id":"m","role":"assistant","text":"Cancelled","at":2,"taskId":"owned"}]}"""
        val json = Json { encodeDefaults = true }
        val restored = decodePersonalState(json, legacy)
        assertEquals("task_cancelled", restored.tasks.single().resultSystemType)
        assertTrue(restored.tasks.single().needsRefresh)
        val store = Store(decodePersonalState(json, json.encodeToString(restored)))
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.updateTask("owned", "cancelled", result = "Found two projects")
        assertEquals("Found two projects", store.state.value.tasks.single().result)
        assertEquals("Found two projects", store.state.value.messages.single().text)
        assertEquals(1, store.state.value.messages.size)
    }

    @Test fun migrationDoesNotMarkOrdinaryOrAlreadyRewrittenUnmarkedText() {
        val json = Json { encodeDefaults = true }
        val task = PersonalTask("owned", "thread", "Material", "Look up material", "user", 1L, status = "cancelled", result = "Cancelled", delivered = true)
        val message = PersonalMessage("m", "assistant", "Cancelled", 2L, taskId = "owned")
        val current = PersonalState(tasks = listOf(task), messages = listOf(message))
        val rewritten = json.encodeToString(current)
        assertTrue(rewritten.contains("\"resultSystemType\":null"))
        assertTrue(rewritten.contains("\"systemType\":null"))
        val reopened = decodePersonalState(json, rewritten)
        assertEquals(current, reopened)
        assertFalse(reopened.tasks.single().needsRefresh)

        val legacyOrdinary = """{"tasks":[{"id":"owned","conversationId":"thread","title":"Material","goal":"Look up material","sourceId":"user","at":1,"status":"cancelled","result":"Ordinary result","delivered":true}],"messages":[{"id":"m","role":"assistant","text":"Ordinary result","at":2,"taskId":"owned"}]}"""
        assertNull(decodePersonalState(json, legacyOrdinary).tasks.single().resultSystemType)
        assertNull(decodePersonalState(json, legacyOrdinary).messages.single().systemType)
    }

    @Test fun unmarkedCancellationTextIsNeverTreatedAsPlaceholder() = runTest {
        val task = PersonalTask("owned", "thread", "Material", "Look up material", "user", 1L)
        val store = Store(PersonalState(tasks = listOf(task)))
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.updateTask("owned", "cancelled", result = "Cancelled")
        agent.updateTask("owned", "cancelled", result = "Should not replace")
        assertEquals("Cancelled", store.state.value.tasks.single().result)
        assertNull(store.state.value.tasks.single().resultSystemType)
        assertEquals("Cancelled", store.state.value.messages.single().text)
        assertNull(store.state.value.messages.single().systemType)
    }

    @Test fun lateStopSummaryUpdatesTheSameBubbleWithoutDuplicatingDelivery() = runTest {
        val task = PersonalTask("owned", "thread", "Material", "Look up material", "user", 1L)
        val store = Store(PersonalState(tasks = listOf(task)))
        val agent = PersonalAgent(store, backgroundScope, { null }, Actions())
        agent.updateTask("owned", "cancelled", result = "Cancelled", resultSystemType = "task_cancelled")
        assertEquals("task_cancelled", store.state.value.messages.single().systemType)
        agent.updateTask("owned", "cancelled", result = "Cancelled", resultSystemType = "task_cancelled")
        assertEquals("task_cancelled", store.state.value.tasks.single().resultSystemType)
        agent.updateTask("owned", "cancelled", result = "Found two projects, not yet finished organising.")
        assertEquals(1, store.state.value.messages.size)
        assertEquals("Found two projects, not yet finished organising.", store.state.value.messages.single().text)
        assertNull(store.state.value.messages.single().systemType)
        assertNull(store.state.value.tasks.single().resultSystemType)
        assertEquals("cancelled", store.state.value.tasks.single().status)
    }

}
