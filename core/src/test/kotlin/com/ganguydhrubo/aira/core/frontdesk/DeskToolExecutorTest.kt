package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskToolExecutorTest {
    /** A fake task port: records the calls received, and dispatched tasks are numbered t1, t2... in order; when [queueAt] is not null the dispatch result is queued. */
    private class FakePort : DeskTaskPort {
        data class Dispatch(val words: String, val note: String, val parent: String)

        val dispatched = mutableListOf<Dispatch>()
        val steered = mutableListOf<Pair<String, String>>()
        val answered = mutableListOf<Pair<String, String>>()
        val cancelled = mutableListOf<String>()
        val states = HashMap<String, MutableStateFlow<TaskState>>()
        val positions = HashMap<String, Int>()
        var queueAt: Int? = null
        var accept = true

        override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome {
            dispatched += Dispatch(words, note, parentConversation)
            val id = "t${dispatched.size}"
            states[id] = MutableStateFlow(TaskState.Idle)
            return queueAt?.let { DispatchOutcome.Queued(id, it) } ?: DispatchOutcome.Started(id)
        }

        /** Dispatched with files: child conversation ids f1, f2...; the original words given by [prepare] are recorded in [withFiles]. */
        val withFiles = mutableListOf<Pair<String, String>>()

        override suspend fun dispatchWithFiles(parentConversation: String, prepare: suspend (child: String) -> String?): DispatchOutcome {
            val id = "f${withFiles.size + 1}"
            val words = prepare(id) ?: return DispatchOutcome.Failed("files_not_ready")
            withFiles += id to words
            states[id] = MutableStateFlow(TaskState.Idle)
            return queueAt?.let { DispatchOutcome.Queued(id, it) } ?: DispatchOutcome.Started(id)
        }

        override fun state(taskId: String): StateFlow<TaskState>? = states[taskId]
        override fun queuePosition(taskId: String): Int? = positions[taskId]
        override fun steer(taskId: String, words: String): Boolean = accept.also { steered += taskId to words }
        override fun answer(taskId: String, words: String): Boolean = accept.also { answered += taskId to words }
        override fun cancel(taskId: String): Boolean = accept.also { cancelled += taskId }
    }

    private var now = 1_000_000L
    private val port = FakePort()
    private val ledger = DeskLedger()
    private val notified = mutableListOf<DeskTaskEntry>()
    /** Checks the user's original words: [said] serves dispatch, adding words and answering, [saidNow] serves cancel; by default it accepts the fragment the model gave as it is. */
    private var said: (String) -> String? = { it }
    private var saidNow: (String) -> String? = { it }
    private val words = object : DeskWords {
        override fun said(fragment: String) = this@DeskToolExecutorTest.said(fragment)
        override fun saidNow(fragment: String) = this@DeskToolExecutorTest.saidNow(fragment)
    }

    private fun executor(words: DeskWords = this.words) = DeskToolExecutor(
        tasks = port, ledger = ledger, words = words, clock = { now },
        conversationId = "c1", onDispatched = { notified += it },
    )

    private fun args(vararg pairs: Pair<String, String>): JsonObject = buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } }

    private fun run(name: String, vararg pairs: Pair<String, String>) =
        runBlocking { executor().execute(name, args(*pairs)) }

    private fun JsonObject.str(key: String) = get(key)?.jsonPrimitive?.content

    private fun dispatch(words: String = "Book the meeting room for tomorrow") =
        run(DeskTools.DISPATCH, "words" to words, "note" to "around 10 am", "title" to "Book meeting room")

    @Test
    fun dispatchRejectsUnverifiedWords() {
        said = { null }
        val result = dispatch()
        assertEquals(buildJsonObject { put("status", "rejected"); put("reason", "words_not_verified") }, result)
        assertTrue(port.dispatched.isEmpty())
        assertTrue(ledger.all().isEmpty())
    }

    @Test
    fun dispatchPassesWordsAndNoteSeparately() {
        val result = dispatch()
        assertEquals(buildJsonObject { put("status", "started"); put("task_id", "t1") }, result)
        assertEquals(listOf(FakePort.Dispatch("Book the meeting room for tomorrow", "around 10 am", "c1")), port.dispatched)
        val entry = DeskTaskEntry("t1", "Book meeting room", "Book the meeting room for tomorrow", now)
        assertEquals(listOf(entry), ledger.all())
        assertEquals(listOf(entry), notified)
    }

    @Test
    fun dispatchQueuedReportsPosition() {
        port.queueAt = 2
        val result = dispatch()
        assertEquals(buildJsonObject { put("status", "queued"); put("task_id", "t1"); put("position", 2) }, result)
        assertEquals(1, ledger.all().size)
    }

    @Test
    fun dispatchFailureIsNotRecorded() {
        val failing = object : DeskTaskPort by port {
            override fun dispatch(words: String, note: String, parentConversation: String) = DispatchOutcome.Failed("no_model")
        }
        val result = runBlocking {
            DeskToolExecutor(failing, ledger, words, { now }, "c1", { notified += it })
                .execute(DeskTools.DISPATCH, args("words" to "check the weather", "title" to "Weather"))
        }
        assertEquals(buildJsonObject { put("status", "failed"); put("reason", "no_model") }, result)
        assertTrue(ledger.all().isEmpty())
        assertTrue(notified.isEmpty())
    }

    @Test
    fun dispatchSameWordsTwiceReturnsExistingTask() {
        dispatch()
        now += DISPATCH_DEDUPE_MS - 1
        val again = dispatch()
        assertEquals(buildJsonObject { put("status", "already_dispatched"); put("task_id", "t1") }, again)
        assertEquals(1, port.dispatched.size)

        now += 2
        val later = dispatch()
        assertEquals("started", later.str("status"))
        assertEquals("t2", later.str("task_id"))
        assertEquals(2, port.dispatched.size)
    }

    @Test
    fun answerAndAddRequireVerifiedWords() {
        dispatch()
        said = { null }
        val rejected = buildJsonObject { put("status", "rejected"); put("reason", "words_not_verified") }
        assertEquals(rejected, run(DeskTools.ANSWER, "task_id" to "t1", "words" to "pick the second one"))
        assertEquals(rejected, run(DeskTools.ADD, "task_id" to "t1", "words" to "also book lunch"))
        assertTrue(port.answered.isEmpty())
        assertTrue(port.steered.isEmpty())

        said = { it }
        val ok = buildJsonObject { put("status", "ok") }
        assertEquals(ok, run(DeskTools.ANSWER, "task_id" to "t1", "words" to "pick the second one"))
        assertEquals(ok, run(DeskTools.ADD, "task_id" to "t1", "words" to "also book lunch"))
        assertEquals(listOf("t1" to "pick the second one"), port.answered)
        assertEquals(listOf("t1" to "also book lunch"), port.steered)
    }

    @Test
    fun portRefusalIsNotAccepted() {
        dispatch()
        port.accept = false
        val refused = buildJsonObject { put("status", "not_accepted") }
        assertEquals(refused, run(DeskTools.ANSWER, "task_id" to "t1", "words" to "ok"))
        assertEquals(refused, run(DeskTools.CANCEL, "task_id" to "t1", "words" to "stop booking"))
    }

    @Test
    fun cancelGoesToPort() {
        dispatch()
        assertEquals(buildJsonObject { put("status", "ok") }, run(DeskTools.CANCEL, "task_id" to "t1", "words" to "stop booking"))
        assertEquals(listOf("t1"), port.cancelled)
    }

    @Test
    fun unknownTaskIdIsRejected() {
        dispatch()
        val unknown = buildJsonObject { put("status", "unknown_task") }
        assertEquals(unknown, run(DeskTools.ADD, "task_id" to "t9", "words" to "also book lunch"))
        assertEquals(unknown, run(DeskTools.ANSWER, "task_id" to "t9", "words" to "ok"))
        assertEquals(unknown, run(DeskTools.CANCEL, "task_id" to "t9"))
        assertEquals(unknown, run(DeskTools.CANCEL))
        assertTrue(port.steered.isEmpty() && port.answered.isEmpty() && port.cancelled.isEmpty())
    }

    @Test
    fun askOwnerIsNotHandledHere() {
        assertEquals(buildJsonObject { put("status", "unsupported") }, run(DeskTools.ASK_OWNER, "question" to "is that ok"))
        assertEquals(buildJsonObject { put("status", "unsupported") }, run("tap"))
    }

    @Test
    fun toolSetsCarryOnlyHandoffTools() {
        fun names(set: DeskToolSet) = DeskTools.specs(set).map { LlmBrain.toolSpec(it).name }.toSet()
        assertEquals(setOf("dispatch_task", "add_to_task", "answer_task", "cancel_task"), names(DeskToolSet.User))
        assertEquals(setOf("ask_owner"), names(DeskToolSet.Phone))
        val dispatchSpec = LlmBrain.toolSpec(DeskTools.specs(DeskToolSet.User).first { LlmBrain.toolSpec(it).name == DeskTools.DISPATCH })
        assertFalse(dispatchSpec.description.startsWith("\""))
    }

    @Test
    fun wordsDescriptionIsVerbatimRule() {
        val withWords = DeskTools.specs(DeskToolSet.User).filter { it.getValue("parameters").jsonObject.getValue("properties").jsonObject.containsKey("words") }
        assertEquals(setOf(DeskTools.DISPATCH, DeskTools.ADD, DeskTools.ANSWER, DeskTools.CANCEL), withWords.map { it.str("name") }.toSet())
        withWords.forEach {
            val words = it.getValue("parameters").jsonObject.getValue("properties").jsonObject.getValue("words").jsonObject
            assertEquals("The user's exact words, copied verbatim; do not rephrase", words.str("description"))
        }
    }

    @Test
    fun lookupNamesAreUnsupported() {
        val unsupported = buildJsonObject { put("status", "unsupported") }
        assertEquals(unsupported, run("check_tasks"))
        assertEquals(unsupported, run("web_search", "query" to "tomorrow's weather"))
        assertEquals(unsupported, run("recall_memory", "query" to "seat"))
        assertTrue(port.dispatched.isEmpty() && port.steered.isEmpty() && port.answered.isEmpty() && port.cancelled.isEmpty())
    }

    @Test
    fun dedupeIgnoresFinishedTask() {
        val finished = listOf(TaskState.Succeeded("Booked"), TaskState.Failed("Full", FailKind.GaveUp), TaskState.Cancelled)
        var latest = dispatch().str("task_id")!!
        finished.forEachIndexed { i, state ->
            // The previous task with the same words has ended: saying the same sentence again within 30 seconds is dispatched as a new task.
            port.states.getValue(latest).value = state
            now += 1_000
            val again = dispatch()
            assertEquals("started", again.str("status"))
            assertEquals("t${i + 2}", again.str("task_id"))
            latest = again.str("task_id")!!
        }
        // The last dispatched one is still running: the same sentence is still treated as a duplicate.
        port.states.getValue("t4").value = TaskState.Running(step = 1, note = "tap")
        now += 1_000
        assertEquals(buildJsonObject { put("status", "already_dispatched"); put("task_id", "t4") }, dispatch())
    }

    @Test
    fun dispatchThrowingPortGivesFailed() {
        val throwing = object : DeskTaskPort by port {
            override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome = error("service gone")
        }
        val result = runBlocking {
            DeskToolExecutor(throwing, ledger, words, { now }, "c1", { notified += it })
                .execute(DeskTools.DISPATCH, args("words" to "check the weather", "title" to "Weather"))
        }
        assertEquals(buildJsonObject { put("status", "failed"); put("reason", "service gone") }, result)
        assertTrue(ledger.all().isEmpty())
        assertTrue(notified.isEmpty())
    }

    @Test
    fun ledgerFindMatchesWordsWithinWindow() {
        ledger.add(DeskTaskEntry("a", "A", "check the weather", 100))
        ledger.add(DeskTaskEntry("b", "B", "check the weather", 200))
        assertEquals("b", ledger.find("check the weather", since = 150)?.taskId)
        assertEquals("b", ledger.find(" check the weather ", since = 0)?.taskId)
        assertNull(ledger.find("check the weather", since = 201))
        assertNull(ledger.find("book a flight", since = 0))
    }
    // A sentence with files: the words the user typed still need checking; it is dispatched as a new task, registered in the ledger and handed to the front desk to follow, in the same shape as dispatch_task
    @Test
    fun dispatchWithFilesChecksWordsAndRecordsTheTask() {
        val result = runBlocking { executor().dispatchWithFiles("Look at this contract", "Review contract") { child -> "Look at this contract\nAttachment: $child/a.pdf" } }
        assertEquals(buildJsonObject { put("status", "started"); put("task_id", "f1") }, result)
        assertEquals(listOf("f1" to "Look at this contract\nAttachment: f1/a.pdf"), port.withFiles)
        val entry = DeskTaskEntry("f1", "Review contract", "Look at this contract", now)
        assertEquals(listOf(entry), ledger.all())
        assertEquals(listOf(entry), notified)
        assertTrue(port.dispatched.isEmpty())

        said = { null }
        val rejected = runBlocking { executor().dispatchWithFiles("not said by the user", "x") { "not said by the user" } }
        assertEquals("rejected", rejected.str("status"))
        assertEquals(1, port.withFiles.size)
    }

    // Only files sent, no words written: there are no original words to check and it is dispatched anyway; when the files were not placed it returns failed and does not register
    @Test
    fun dispatchWithFilesWithoutWordsAndFailedPrepare() {
        said = { null }
        val onlyFiles = runBlocking { executor().dispatchWithFiles("", "a.pdf") { "Attachment: a.pdf" } }
        assertEquals("started", onlyFiles.str("status"))
        assertEquals("a.pdf", ledger.all().single().title)
        val failed = runBlocking { executor().dispatchWithFiles("", "b.pdf") { null } }
        assertEquals(buildJsonObject { put("status", "failed"); put("reason", "files_not_ready") }, failed)
        assertEquals(1, ledger.all().size)
    }

    // What is handed to the background is the whole sentence the fragment sits in: dropping the negation cannot change the user's meaning
    @Test
    fun dispatchHandsOverTheWholeSentence() {
        val sentence = "Do not delete those photos, first help me see how many there are"
        said = { f -> sentence.takeIf { f in it } }
        assertEquals("started", dispatch("delete those photos").str("status"))
        assertEquals(sentence, port.dispatched.single().words)
        assertEquals(sentence, ledger.all().single().words)
    }

    @Test
    fun addAndAnswerHandOverTheWholeSentence() {
        dispatch()
        val sentence = "Not this one, switch to the one downstairs"
        said = { f -> sentence.takeIf { f in it } }
        run(DeskTools.ADD, "task_id" to "t1", "words" to "switch to the one downstairs")
        run(DeskTools.ANSWER, "task_id" to "t1", "words" to "the one downstairs")
        assertEquals(listOf("t1" to sentence), port.steered)
        assertEquals(listOf("t1" to sentence), port.answered)
    }

    // One sentence starting two tasks: both carry the whole sentence and are not treated as duplicates for having the same words; dispatching the same one again counts as a duplicate
    @Test
    fun oneSentenceCanStartTwoTasks() {
        val sentence = "Book me sushi, then check the exchange rate"
        said = { f -> sentence.takeIf { f in it } }
        val first = run(DeskTools.DISPATCH, "words" to "Book me sushi", "title" to "Book sushi")
        val second = run(DeskTools.DISPATCH, "words" to "then check the exchange rate", "title" to "Check exchange rate")
        assertEquals(listOf("started", "started"), listOf(first.str("status"), second.str("status")))
        assertEquals(listOf(sentence, sentence), port.dispatched.map { it.words })
        val again = run(DeskTools.DISPATCH, "words" to "then check the exchange rate", "title" to "Check exchange rate")
        assertEquals(buildJsonObject { put("status", "already_dispatched"); put("task_id", "t2") }, again)
    }

    // Cancel also needs the user's words from this turn: ones not given, or only said earlier, do not stop it
    @Test
    fun cancelNeedsTheCurrentTurnsWords() {
        dispatch()
        val rejected = buildJsonObject { put("status", "rejected"); put("reason", "words_not_verified") }
        assertEquals(rejected, run(DeskTools.CANCEL, "task_id" to "t1"))
        saidNow = { null }
        assertEquals(rejected, run(DeskTools.CANCEL, "task_id" to "t1", "words" to "stop booking"))
        assertTrue(port.cancelled.isEmpty())
        saidNow = { it }
        assertEquals(buildJsonObject { put("status", "ok") }, run(DeskTools.CANCEL, "task_id" to "t1", "words" to "stop booking"))
        assertEquals(listOf("t1"), port.cancelled)
    }

    // A turn the user did not start (a report): no original words are recognised, and none of the four tools touches the background
    @Test
    fun noWordsAreAcceptedOnAReportTurn() {
        dispatch()
        val none = executor(DeskWords.None)
        val rejected = buildJsonObject { put("status", "rejected"); put("reason", "words_not_verified") }
        runBlocking {
            assertEquals(rejected, none.execute(DeskTools.DISPATCH, args("words" to "Book the meeting room for tomorrow", "title" to "x")))
            assertEquals(rejected, none.execute(DeskTools.ADD, args("task_id" to "t1", "words" to "also book lunch")))
            assertEquals(rejected, none.execute(DeskTools.ANSWER, args("task_id" to "t1", "words" to "calculator")))
            assertEquals(rejected, none.execute(DeskTools.CANCEL, args("task_id" to "t1", "words" to "stop booking")))
            assertEquals(rejected, none.dispatchWithFiles("Look at this contract", "x") { "Look at this contract" })
        }
        assertEquals(1, port.dispatched.size)
        assertTrue(port.steered.isEmpty() && port.answered.isEmpty() && port.cancelled.isEmpty() && port.withFiles.isEmpty())
    }
}
