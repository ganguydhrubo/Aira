package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.memory.MemoryExtractor
import com.ganguydhrubo.aira.core.learn.memory.MemoryKind
import com.ganguydhrubo.aira.core.learn.memory.MemorySource
import com.ganguydhrubo.aira.settings.MemorySwitches
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.assembly.knownTools

class RunLearningMemoryTest {
    private val catalog = GuideCatalog.loadBundled()
    private val extractJson = """{"ops":[{"op":"add","kind":"preference","content":"User does not want cilantro in takeaway orders","quote":"no cilantro from now on"}]}"""

    private fun aftermath(utterances: List<String>, saved: List<com.ganguydhrubo.aira.core.learn.memory.Change> = emptyList()) = RunAftermath(
        "conv-1", "run-1", "Order takeaway", TaskState.Succeeded("ok"), utterances, saved, listOf("x"), emptySet(), knownTools(), events = { emptyList() },
    )

    @Test fun extractsFromUserWordsWithConversationSource() {
        val store = memoryStore()
        val model = TextModel(extractJson)
        val notes = runBlocking {
            RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(model), null, { "d" }).learn(aftermath(listOf("Order takeaway, no cilantro from now on")))
        }
        assertEquals(listOf("Remembered: User does not want cilantro in takeaway orders"), notes.memoryNotes.map { n -> n.text(store.items.value.find { it.id == n.memoryId }) })
        assertEquals(listOf("x"), notes.usedMemory)
        assertEquals("conv-1", store.items.value.single().source.conversationId)
        assertEquals("Ui", store.items.value.single().source.channel)
        assertEquals("run-1", notes.runId)
    }

    @Test fun autoRememberOffSkipsExtractionButKeepsSavedNotes() {
        val store = memoryStore()
        val saved = store.add(MemoryKind.fact, "User lives in Pune", emptyList(), MemorySource("user_said", "I live in Pune", atMs = 1)).getOrThrow()
        val model = TextModel(extractJson)
        val notes = runBlocking {
            RunLearning(MemorySwitches(autoRemember = false), store, MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("no cilantro from now on"), listOf(saved)))
        }
        assertTrue(model.requests.isEmpty())
        assertEquals(listOf("Remembered: User lives in Pune"), notes.memoryNotes.map { n -> n.text(store.items.value.find { it.id == n.memoryId }) })
    }

    @Test fun noUtterancesNoCall() {
        val model = TextModel(extractJson)
        runBlocking { RunLearning(MemorySwitches(), memoryStore(), MapSkills(), catalog, MemoryExtractor(model), null, { "d" }).learn(aftermath(emptyList())) }
        assertTrue(model.requests.isEmpty())
    }

    @Test fun noRunIdNoExtraction() {
        val model = TextModel(extractJson)
        runBlocking {
            RunLearning(MemorySwitches(), memoryStore(), MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("no cilantro from now on")).copy(runId = null))
        }
        assertTrue(model.requests.isEmpty())
    }

    // The conversation has a notification reminder (words written by someone else): what the user says here is not extracted into memory automatically; what the task explicitly asks to remember (written by memory_save) works as usual
    @Test fun conversationWithNoticesIsNotMinedForMemory() {
        val store = memoryStore()
        val saved = store.add(MemoryKind.fact, "User lives in Pune", emptyList(), MemorySource("user_said", "I live in Pune", atMs = 1)).getOrThrow()
        val model = TextModel(extractJson)
        val notes = runBlocking {
            RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("OK, do as he said, no cilantro from now on"), listOf(saved)).copy(noticeTainted = true))
        }
        assertTrue(model.requests.isEmpty())
        assertEquals(listOf("Remembered: User lives in Pune"), notes.memoryNotes.map { n -> n.text(store.items.value.find { it.id == n.memoryId }) })
    }

    // This task read notifications with a tool: like reading a web page, memory is not extracted automatically from what the user said this time
    @Test fun aRunThatReadNotificationsIsNotMinedForMemory() {
        val model = TextModel(extractJson)
        val read = com.ganguydhrubo.aira.core.run.record.RunEvent.Activity(0, 1, "observe", com.ganguydhrubo.aira.core.general.NOTICES_READ)
        runBlocking {
            RunLearning(MemorySwitches(), memoryStore(), MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("OK, do as he said, no cilantro from now on")).copy(events = { listOf(read) }))
        }
        assertTrue(model.requests.isEmpty())
        // Other read-only tools are not affected
        val other = com.ganguydhrubo.aira.core.run.record.RunEvent.Activity(0, 1, "observe", "history_read")
        runBlocking {
            RunLearning(MemorySwitches(), memoryStore(), MapSkills(), catalog, MemoryExtractor(model), null, { "d" })
                .learn(aftermath(listOf("Order takeaway, no cilantro from now on")).copy(events = { listOf(other) }))
        }
        assertEquals(1, model.requests.size)
    }

    // This task started with a piece obtained from notifications: what the user says this time is mostly a response to what someone else wrote in it, so memory is not extracted automatically.
    // Starting from a real run of the task: AgentLoop runs with that piece, the run record has that entry, and learning after the task therefore does not extract
    @Test fun aRunGivenNotificationContextIsNotMinedForMemory() = runBlocking {
        fun run(observed: String?): Int {
            val store = memoryStore()
            val utterances = com.ganguydhrubo.aira.core.learn.memory.UserUtterances()
            val events = mutableListOf<com.ganguydhrubo.aira.core.run.record.RunEvent>()
            val screen = java.lang.reflect.Proxy.newProxyInstance(
                com.ganguydhrubo.aira.core.screen.uistate.ScreenPort::class.java.classLoader, arrayOf(com.ganguydhrubo.aira.core.screen.uistate.ScreenPort::class.java),
            ) { _, m, _ ->
                when {
                    m.name == "getAppAccess" -> com.ganguydhrubo.aira.core.device.access.AppAccessPolicy.ALLOW
                    m.returnType == Boolean::class.javaPrimitiveType -> false
                    else -> error("Unexpected screen access: ${m.name}")
                }
            } as com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
            val dispatcher = com.ganguydhrubo.aira.core.assembly.toolDispatcher(screen, memory = store, utterances = utterances)
            val agent = com.ganguydhrubo.aira.core.agent.AgentLoop(TextModel("OK"), dispatcher, "base", memory = store, observed = observed,
                sink = object : com.ganguydhrubo.aira.core.run.record.RunSink { override fun event(e: com.ganguydhrubo.aira.core.run.record.RunEvent) { events += e } })
            val goal = "OK, do as he said, no cilantro from now on"
            val end = runBlocking { agent.run(goal, emptyList()) }
            assertTrue(end is TaskState.Succeeded)
            assertEquals(observed != null, agent.carriedObserved)
            val extraction = TextModel(extractJson)
            // The conversation has no notification reminder (noticeTainted is false): rely only on the entry in the run record
            val aftermath = RunAftermath("conv", "run", goal, end, utterances.all, emptyList(), emptyList(),
                dispatcher.definitions().map { it.name }.toSet(), dispatcher.index, events = { events })
            runBlocking { RunLearning(MemorySwitches(), store, MapSkills(), catalog, MemoryExtractor(extraction), null, { "id" }).learn(aftermath) }
            return extraction.requests.size
        }
        val observed = com.ganguydhrubo.aira.core.proactive.ObservedContext.render(listOf("People in the group said no cilantro when ordering"), emptyList(), emptyList(), emptyList())!!
        assertEquals(0, run(observed))
        // The same task without that piece is extracted as usual
        assertEquals(1, run(null))
    }
}
