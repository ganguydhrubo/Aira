package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.task.TaskGate

import com.ganguydhrubo.aira.cap.sandbox.ImportResult
import com.ganguydhrubo.aira.chat.BranchCopyResult
import com.ganguydhrubo.aira.chat.BranchOrigin
import com.ganguydhrubo.aira.chat.BranchWorkspace
import com.ganguydhrubo.aira.chat.RetryAttachmentResult
import com.ganguydhrubo.aira.chat.RetryAttachmentStatus
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.chat.CurrentChat
import com.ganguydhrubo.aira.chat.DeleteBatch
import com.ganguydhrubo.aira.chat.SharedDraft
import com.ganguydhrubo.aira.chat.SharedDraftAttachment
import com.ganguydhrubo.aira.chat.SharedDraftStore
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.agent.AttachmentLines
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.settings.AccessibilityState
import com.ganguydhrubo.aira.settings.ModelChoice
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.settings.Problem
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.settings.SystemStatus
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import com.ganguydhrubo.aira.task.QueuedFollowUp
import com.ganguydhrubo.aira.task.QueuedSource
import com.ganguydhrubo.aira.chat.ui.PipPhysics.Corner
import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.core.screen.user.UserScreenMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.ganguydhrubo.aira.files.ui.LibraryAttachmentResult
import com.ganguydhrubo.aira.files.ui.LibraryFileHandle
import com.ganguydhrubo.aira.files.ui.LibraryStaged
import com.ganguydhrubo.aira.settings.ui.models.Page
import com.ganguydhrubo.aira.settings.ui.models.refresh

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    @get:Rule val texts = PlainTexts()

    @get:Rule val tmp = TemporaryFolder()

    @Test fun readAloudReportsFailureAndAllowsRetry() = runTest {
        val errors = mutableListOf<String>()
        var attempts = 0
        val app = com.ganguydhrubo.aira.AiraApp()
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            speakText = { text -> app.speak(text) { if (++attempts == 1) throw java.io.IOException("offline") } },
            voiceFailed = errors::add)
        vm.speak("Hello")
        runCurrent()
        assertEquals(1, errors.size)
        assertTrue(errors.single().contains("offline"))
        vm.speak("Try again")
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(1, errors.size)
    }

    @Test fun readAloudCancellationDoesNotBecomeAPlaybackError() = runTest {
        val errors = mutableListOf<String>()
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            speakText = { throw kotlinx.coroutines.CancellationException("stopped") },
            voiceFailed = errors::add)
        vm.speak("Hello")
        runCurrent()
        assertTrue(errors.isEmpty())
    }

    private val state = MutableStateFlow<TaskState>(TaskState.Idle)
    private val stage = MutableStateFlow(Takeover.Stage.None)
    private val calls = mutableListOf<String>()
    private val acts = MutableStateFlow<List<RunEvent.Activity>>(emptyList())
    private val steerFlow = MutableStateFlow<List<SteerNote>>(emptyList())
    private val followUpFlow = MutableStateFlow<List<QueuedFollowUp>>(emptyList())
    private val steerIds = mutableListOf<String>()
    private var canWithdraw = true
    private var queueSaveSucceeds = true
    private val queueStartIfIdle = mutableListOf<Boolean>()
    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) { calls += "start:$goal" }
        override fun steer(conversationId: String, messageId: String, text: String) { calls += "steer:$text"; steerIds += messageId }
        override fun enqueueFollowUp(conversationId: String, messageId: String, text: String, startIfIdle: Boolean): Boolean {
            calls += "queue:$text"; steerIds += messageId; queueStartIfIdle += startIfIdle
            if (!queueSaveSucceeds) return false
            followUpFlow.value = followUpFlow.value + QueuedFollowUp(messageId, conversationId, text)
            return true
        }
        override fun cancelFollowUp(conversationId: String, messageId: String): Boolean {
            calls += "cancelQueued:$messageId"
            followUpFlow.value = followUpFlow.value.filterNot { it.id == messageId }
            return true
        }
        override fun drainFollowUps(conversationId: String) { calls += "drain:$conversationId" }
        override fun withdrawSteer(conversationId: String, messageId: String): Boolean {
            calls += "withdraw:$messageId"
            return canWithdraw
        }
        override fun cancel() { calls += "cancel" }
        override fun resume() { calls += "resume" }
        override fun takeOver() { calls += "takeOver" }
        override fun handBack() { calls += "handBack" }
        override fun finishedMyself() { calls += "finishedMyself" }
        override fun skip() { calls += "skip" }
        override fun answer(text: String) { calls += "answer:$text" }
        override fun approve(key: Int) { calls += "approve:$key" }
        override fun decline(key: Int) { calls += "decline:$key" }
        override fun show(conversationId: String) { calls += "show:$conversationId" }
        override fun cancelIn(conversationId: String) { calls += "cancel@$conversationId" }
        override fun resumeIn(conversationId: String) { calls += "resume@$conversationId" }
        override fun answerIn(conversationId: String, text: String) { calls += "answer@$conversationId:$text" }
        override fun approveIn(conversationId: String, key: Int) { calls += "approve@$conversationId:$key" }
        override fun togglePipSoundIn(conversationId: String) { calls += "toggle-sound@$conversationId" }
    }

    private val ready = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)
    private val ok = Prerequisites.check(ready, hasMainModel = true)

    private fun TestScope.vm(store: ConversationStore = ConversationStore(tmp.newFolder())) =
        ChatViewModel(backgroundScope, state, stage, actions, store, appLabel = { if (it == "com.chat") "Chat" else it },
            activities = acts, steers = steerFlow, followUps = followUpFlow).also { runCurrent() }

    /** Same as [vm], but lets you say whether this screen is open. */
    private fun TestScope.vmWithScreen(open: MutableStateFlow<Boolean>) =
        ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            appLabel = { if (it == "com.chat") "Chat" else it }, activities = acts, steers = steerFlow,
            screenOpen = open, followUps = followUpFlow).also { runCurrent() }

    private fun TestScope.emit(s: TaskState) {
        state.value = s
        runCurrent()
    }

    /** One more thing actually done is added to the run events. */
    private fun TestScope.did(step: Int, kind: String, tool: String, target: String?, effect: String = "completed", title: String? = null, failed: Boolean = false) {
        acts.value = acts.value + RunEvent.Activity(0, step, kind, tool, target, effect, title = title, failed = failed)
        runCurrent()
    }

    // Notification reminder turn (written straight into the conversation by Aira, no task ran): no user bubble and no run record to view; opening it twice on the same day gives two turns, each its own
    @Test fun noticeTurnsHaveNoUserBubbleAndNoRunToOpen() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("talk", Turn("", "I picked 1 item from the notifications", "succeeded", runId = "notice:n1"))
        store.append("talk", Turn("Please reply for me", "Replied", "succeeded", runId = "run-1"))
        val vm = ChatViewModel(backgroundScope, MutableStateFlow(TaskState.Idle), stage, actions, store, parallelFlag = { false }, sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("talk")
        runCurrent()
        val (notice, reply) = vm.ui.value.exchanges
        assertEquals("", notice.goal)
        assertEquals("notice:n1", notice.runId)
        assertNull(notice.recordedRun)
        assertEquals("I picked 1 item from the notifications", (notice.status as ExchangeStatus.Done).answer)
        assertEquals("run-1", reply.recordedRun)
        // The rows on the page match what is drawn: a time row first, a reminder turn has only the answer row, and a normal turn has the original words and the answer, two rows
        assertEquals(1 + 1 + 2, chatItemCount(vm.ui.value.exchanges, kept = null, phoneSetupRow = null, hasBlocked = false))
        // A reminder turn written while the conversation is open: appended at the end, the earlier ones stay as they are and are not merged
        store.append("talk", Turn("", "I picked 2 items from the notifications", "succeeded", runId = "notice:n2"))
        runCurrent()
        assertEquals(listOf("notice:n1", "run-1", "notice:n2"), vm.ui.value.exchanges.map { it.runId })
        assertEquals(listOf("I picked 1 item from the notifications", "Replied", "I picked 2 items from the notifications"), vm.ui.value.exchanges.map { (it.status as ExchangeStatus.Done).answer })
    }

    @Test fun workflowConversationCanOpenWhileRunningAndPreservesDraft() = runTest {
        val active = MutableStateFlow<List<String>>(emptyList())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            activeConversations = active, parallelFlag = { false }, runGoal = { "workflow step" })
        runCurrent()
        vm.openConversation("original")
        vm.input("draft to keep")
        vm.quote(QuoteMessage.From.Aira, "quoted result")
        active.value = listOf("step")
        emit(TaskState.Running(1, "working"))
        vm.openWorkflowConversation("step")
        assertEquals("step", vm.ui.value.conversationId)
        assertTrue(calls.contains("show:step"))
        assertFalse(calls.any { it.startsWith("start:") })
        active.value = emptyList()
        emit(TaskState.Idle)
        vm.openWorkflowConversation("original")
        assertEquals("draft to keep", vm.ui.value.input)
        assertEquals("quoted result", vm.ui.value.quote?.text)
    }

    @Test fun draftsStayWithTheirConversationInSerialAndParallelModes() = runTest {
        for (parallel in listOf(false, true)) {
            val vm = ChatViewModel(backgroundScope, MutableStateFlow(TaskState.Idle), stage, actions,
                ConversationStore(tmp.newFolder()), parallelFlag = { parallel }, sandboxReady = MutableStateFlow(true))
            runCurrent()
            vm.openConversation("a")
            vm.input("draft A")
            vm.quote(QuoteMessage.From.Aira, "answer A")
            vm.attach(listOf("content://files/a.pdf"))
            runCurrent()
            vm.openConversation("b")
            assertEquals("", vm.ui.value.input)
            assertTrue(vm.ui.value.attachments.isEmpty())
            assertNull(vm.ui.value.quote)
            assertTrue(vm.ui.value.attachEnabled)
            vm.input("draft B")
            vm.openConversation("a")
            assertEquals("draft A", vm.ui.value.input)
            assertEquals("answer A", vm.ui.value.quote?.text)
            assertEquals(listOf("content://files/a.pdf"), vm.ui.value.attachments.map { it.uri })
            vm.openConversation("a")
            assertEquals("draft A", vm.ui.value.input)
            vm.openConversation("b")
            assertEquals("draft B", vm.ui.value.input)
        }
    }

    @Test fun unsentNewConversationCanBeReopenedAndDeleted() = runTest {
        val vm = vm()
        vm.input("\nnot sent yet")
        val first = vm.ui.value.conversationId!!
        vm.newConversation()
        vm.input("another draft")
        val second = vm.ui.value.conversationId!!
        runCurrent()
        assertEquals(setOf(first, second), vm.draftConversations.value.map { it.id }.toSet())
        assertEquals("not sent yet", vm.draftConversations.value.first { it.id == first }.title)
        vm.openConversation(first)
        assertEquals("\nnot sent yet", vm.ui.value.input)
        vm.deleteConversation(first)
        runCurrent()
        assertEquals(listOf(second), vm.draftConversations.value.map { it.id })
        vm.openConversation(second)
        assertEquals("another draft", vm.ui.value.input)
    }

    @Test fun openingAtAMessageKeepsTheTargetForTheChatPage() = runTest {
        val vm = vm()
        vm.openConversation("a")
        vm.openConversationAt("b", ChatTarget.Message(1, null))
        assertEquals("b", vm.ui.value.conversationId)
        assertEquals(ChatTarget.Message(1, null), vm.jump.value?.target)

        val first = vm.jump.value!!
        vm.consumeJump(first)
        assertNull(vm.jump.value)

        // Jumping again must also work when already in this conversation; serial makes the chat page treat the same spot as a new request
        vm.openConversationAt("b", ChatTarget.Status(2))
        assertEquals("b", vm.ui.value.conversationId)
        assertEquals(ChatTarget.Status(2), vm.jump.value?.target)
        assertTrue(vm.jump.value!!.serial > first.serial)
    }

    @Test fun parallelRunningTasksKeepTheirDrafts() = runTest {
        val running = MutableStateFlow<TaskState>(TaskState.Running(1, "working"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            parallelFlag = { true }, activeConversations = MutableStateFlow(listOf("a", "b")),
            runGoal = { "task $it" }, runState = { running }, sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.switchTo("a")
        vm.input("A next task")
        runCurrent()
        vm.switchTo("b")
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
        assertEquals("", vm.ui.value.input)
        vm.input("B correction")
        vm.switchTo("a")
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
        assertEquals("A next task", vm.ui.value.input)
        vm.switchTo("b")
        assertEquals("B correction", vm.ui.value.input)
        assertTrue(calls.none { it.startsWith("start:") || it.startsWith("steer:") || it.startsWith("queue:") })
    }

    @Test fun aPendingCallQuestionTakesTheNextMessageInItsConversation() = runTest {
        val answered = mutableListOf<Pair<String, String>>()
        var waiting = true
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            ownerAnswer = { id, text -> if (waiting && id == "a") { waiting = false; answered += id to text; true } else false },
            activities = acts, steers = steerFlow, followUps = followUpFlow).also { runCurrent() }
        vm.openConversation("a")
        vm.input("Sunday works too")
        // A phone call is waiting for the owner to reply: this sentence goes to the call, no task is started, and the input box is cleared
        assertTrue(vm.send(vm.ui.value.input, ok))
        assertEquals(listOf("a" to "Sunday works too"), answered)
        assertTrue(calls.none { it.startsWith("start:") })
        assertEquals("", vm.ui.value.input)
        // Once answered: the next sentence starts a task as usual
        assertTrue(vm.send("Set an alarm for me", ok))
        assertTrue("start:Set an alarm for me" in calls)
    }

    @Test fun failedSendKeepsDraftAndSuccessfulSendOnlyClearsItsConversation() = runTest {
        val vm = vm()
        vm.openConversation("a")
        vm.input("draft A")
        vm.openConversation("b")
        vm.input("draft B")
        assertFalse(vm.send(vm.ui.value.input, Prerequisites.check(ready, hasMainModel = false)))
        assertEquals("draft B", vm.ui.value.input)
        assertTrue(vm.send(vm.ui.value.input, ok))
        assertEquals("", vm.ui.value.input)
        emit(TaskState.Succeeded("done"))
        vm.openConversation("a")
        assertEquals("draft A", vm.ui.value.input)
    }

    @Test fun unsentDraftsKeepTheirSidebarActionsAndStayAheadOfOldHistory() = runTest {
        val store = ConversationStore(tmp.newFolder())
        repeat(55) { store.append("old-$it", Turn("old $it", "done", "succeeded")) }
        val vm = vm(store)
        vm.input("unsent")
        val id = vm.ui.value.conversationId!!
        vm.renameConversation(id, "renamed draft")
        vm.setPinned(id, true)
        runCurrent()
        val all = vm.withDrafts(store.list())
        assertEquals(id, all.first().id)
        assertEquals("renamed draft", all.first().title)
        assertTrue(all.first().pinnedAt != null)
        val rows = drawerSections(all, CurrentConversation(id, false, "", ""), emptyList(), { null }, true, 1L)
        assertEquals(id, rows.pinned.single().id)
        assertEquals("", rows.pinned.single().time)
        vm.setPinned(id, false)
        assertEquals(id, vm.withDrafts(store.list()).first().id)
    }

    @Test fun delayedAttachmentDescriptionReturnsToItsOriginalDraftAndIgnoresDeletion() = runTest {
        var described = CompletableDeferred<List<PendingAttachment>>()
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true), describeAttachments = { described.await() })
        runCurrent()
        vm.openConversation("a")
        vm.attach(listOf("content://a.pdf"))
        vm.openConversation("b")
        vm.input("B")
        described.complete(listOf(PendingAttachment("content://a.pdf", "a.pdf", 1)))
        runCurrent()
        assertTrue(vm.ui.value.attachments.isEmpty())
        assertEquals("B", vm.ui.value.input)
        vm.openConversation("a")
        assertEquals("a.pdf", vm.ui.value.attachments.single().name)
        vm.attach(listOf("content://stale.pdf"), "b")
        runCurrent()
        assertEquals(1, vm.ui.value.attachments.size)
        described = CompletableDeferred()
        vm.attach(listOf("content://late.pdf"))
        runCurrent()
        vm.deleteConversation("a")
        described.complete(listOf(PendingAttachment("content://late.pdf", "late.pdf", 1)))
        runCurrent()
        assertTrue(vm.draftConversations.value.none { it.id == "a" })
        assertTrue(vm.ui.value.attachments.isEmpty())
        described = CompletableDeferred()
        vm.attach(listOf("content://late.pdf"))
        runCurrent()
        assertTrue(vm.send("already started", ok))
        described.complete(listOf(PendingAttachment("content://late.pdf", "late.pdf", 1)))
        runCurrent()
        assertTrue(vm.ui.value.attachments.isEmpty())
    }

    @Test fun deviceImportKeepsOriginalDraftAndReportsPartialFailure() = runTest {
        val gate = CompletableDeferred<Unit>()
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        vm.importDeviceAttachments("a", listOf("/good.pdf", "/bad.pdf")) { path, id ->
            assertEquals("a", id)
            gate.await()
            if (path.contains("bad")) throw IllegalStateException()
            com.ganguydhrubo.aira.core.workspace.DeviceFileImport("/workspace/inbox/good.pdf", 12)
        }
        runCurrent()
        assertTrue(vm.ui.value.importing)
        assertFalse(vm.send("hello", ok))
        vm.openConversation("b")
        gate.complete(Unit)
        runCurrent()
        assertTrue(vm.ui.value.attachments.isEmpty())
        vm.openConversation("a")
        assertFalse(vm.ui.value.importing)
        assertEquals("a", vm.ui.value.attachments.single().workspaceConversationId)
        assertEquals("bad.pdf", vm.ui.value.rejectedAttachments.single().name)
    }

    @Test fun deviceImportOnlyCopiesAvailableAttachmentSlots() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        repeat(8) { vm.addLibraryAttachment("a", PendingAttachment("content://$it", "$it.pdf", 1)) }
        val copied = mutableListOf<String>()
        vm.importDeviceAttachments("a", listOf("/one", "/two")) { path, _ ->
            copied += path
            com.ganguydhrubo.aira.core.workspace.DeviceFileImport("/workspace/inbox/one", 1)
        }
        runCurrent()
        assertEquals(listOf("/one"), copied)
        assertEquals(9, vm.ui.value.attachments.size)
        assertEquals(1, vm.ui.value.overLimit)
    }

    @Test fun deviceImportFinishesBeforeConversationDeletion() = runTest {
        val gate = CompletableDeferred<Unit>()
        var deleted = false
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true), removeConversation = { deleted = true })
        runCurrent()
        vm.openConversation("a")
        vm.importDeviceAttachments("a", listOf("/file")) { _, _ ->
            gate.await()
            com.ganguydhrubo.aira.core.workspace.DeviceFileImport("/workspace/inbox/file", 1)
        }
        runCurrent()
        vm.deleteConversation("a")
        runCurrent()
        assertFalse(deleted)
        gate.complete(Unit)
        runCurrent()
        assertTrue(deleted)
        assertTrue(vm.draftConversations.value.none { it.id == "a" })
    }

    @Test fun libraryAttachmentMergesIntoTargetDraftWithoutSwitchingOrOverwriting() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        vm.input("draft A")
        vm.openConversation("b")
        vm.input("draft B")
        val attachment = PendingAttachment("content://library/a", "a.pdf", 1)
        assertEquals(LibraryAttachmentResult.Added, vm.addLibraryAttachment("a", attachment))
        assertEquals("draft B", vm.ui.value.input)
        assertTrue(vm.ui.value.attachments.isEmpty())
        vm.openConversation("a")
        assertEquals("draft A", vm.ui.value.input)
        assertEquals(listOf(attachment), vm.ui.value.attachments)
        repeat(8) { assertEquals(LibraryAttachmentResult.Added, vm.addLibraryAttachment("a", PendingAttachment("content://library/$it", "$it.pdf", 1))) }
        assertEquals(LibraryAttachmentResult.Full, vm.addLibraryAttachment("a", PendingAttachment("content://library/overflow", "overflow.pdf", 1)))
        assertEquals(9, vm.ui.value.attachments.size)
        vm.deleteConversation("a")
        assertEquals(LibraryAttachmentResult.Unavailable, vm.addLibraryAttachment("a", attachment))
    }

    @Test fun librarySourceIsAddedOncePerDraftAndDuplicateCopyIsReleased() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        vm.input("existing draft")
        val source = LibraryFileHandle.Workspace("origin", "/workspace/inbox/a.pdf")
        val first = PendingAttachment("content://library/first", "a.pdf", 1)
        val duplicate = PendingAttachment("content://library/second", "a.pdf", 1)
        var firstReleased = 0
        var duplicateReleased = 0
        val existing = PendingAttachment("content://other/file", "other.txt", 1)
        assertEquals(LibraryAttachmentResult.Added, vm.addLibraryAttachment("a", existing))
        assertEquals(LibraryAttachmentResult.Added, vm.addLibraryAttachment("a", first, source) { firstReleased++ })
        vm.openConversation("b")
        assertEquals(LibraryAttachmentResult.Added, vm.addLibraryAttachment("a", duplicate, source) { duplicateReleased++ })
        assertEquals(1, duplicateReleased)
        assertEquals(0, firstReleased)
        vm.openConversation("a")
        assertEquals("existing draft", vm.ui.value.input)
        assertEquals(listOf(existing, first), vm.ui.value.attachments)
        vm.removeAttachment(first.uri)
        assertEquals(1, firstReleased)
        assertEquals(LibraryAttachmentResult.Added, vm.addLibraryAttachment("a", duplicate, source))
        assertEquals(listOf(existing, duplicate), vm.ui.value.attachments)
    }

    @Test fun libraryCopiesRemainWhileReferencedOrImportingAndReleaseAfterward() = runTest {
        val imported = CompletableDeferred<ImportResult>()
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true), importAttachments = { _, _ -> imported.await() })
        runCurrent()
        vm.openConversation("a")
        var released = 0
        val item = PendingAttachment("content://library/copy", "copy.pdf", 1)
        assertEquals(LibraryAttachmentResult.Added, vm.addLibraryAttachment("a", item) { released++ })
        assertEquals(LibraryAttachmentResult.Added, vm.addLibraryAttachment("b", item))
        vm.removeAttachment(item.uri)
        assertEquals(0, released)
        vm.openConversation("b")
        assertTrue(vm.send("send", ok))
        runCurrent()
        vm.deleteConversation("b")
        assertEquals(0, released)
        imported.complete(ImportResult(listOf("/workspace/inbox/copy.pdf" to 1L), emptyList()))
        runCurrent()
        assertEquals(1, released)
    }

    @Test fun replacingSharedDraftReleasesLibraryCopies() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true), sharedDrafts = SharedDraftStore(tmp.newFolder()))
        runCurrent()
        vm.openConversation("a")
        var replacedReleased = 0
        val first = PendingAttachment("content://library/first", "first.pdf", 1)
        vm.addLibraryAttachment("a", first) { replacedReleased++ }
        assertTrue(vm.openSharedDraft(SharedDraft("", "replacement"), inCurrentConversation = true))
        assertEquals(0, replacedReleased)
        assertTrue(vm.confirmPendingSharedDraft())
        assertEquals(1, replacedReleased)
        assertEquals("replacement", vm.ui.value.input)
    }

    @Test fun libraryCopyIsReleasedAfterSuccessfulSend() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true),
            importAttachments = { _, _ -> ImportResult(listOf("/workspace/inbox/a.pdf" to 1L), emptyList()) })
        runCurrent()
        vm.openConversation("a")
        var released = 0
        vm.addLibraryAttachment("a", PendingAttachment("content://library/a", "a.pdf", 1)) { released++ }
        assertTrue(vm.send("send", ok))
        runCurrent()
        assertEquals(1, released)
    }

    @Test fun libraryBatchAddsFilesInOrderWithoutSwitchingDrafts() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        vm.input("draft A")
        vm.openConversation("b")
        vm.input("draft B")
        val handles = (1..3).map { LibraryFileHandle.Workspace("origin", "/workspace/inbox/$it.pdf") }
        val plan = vm.planLibraryAttachments("a", handles)
        assertNotNull(plan)
        assertEquals(handles, plan!!.accepted)
        var released = 0
        val staged = handles.mapIndexed { index, source ->
            LibraryStaged(PendingAttachment("content://library/$index", "${index + 1}.pdf", 1), source) { released++ }
        }
        val result = vm.addLibraryAttachments("a", staged, plan.overLimit)
        assertEquals(3, result.added)
        assertEquals(0, result.duplicates)
        assertEquals(0, result.full)
        assertFalse(result.unavailable)
        assertEquals(0, released)
        assertEquals("draft B", vm.ui.value.input)
        assertTrue(vm.ui.value.attachments.isEmpty())
        vm.openConversation("a")
        assertEquals("draft A", vm.ui.value.input)
        assertEquals(listOf("1.pdf", "2.pdf", "3.pdf"), vm.ui.value.attachments.map { it.name })
    }

    @Test fun libraryBatchPlanSkipsDuplicateSourcesAndStopsAtCapacity() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        val existing = LibraryFileHandle.Workspace("origin", "/workspace/inbox/existing.pdf")
        assertEquals(LibraryAttachmentResult.Added,
            vm.addLibraryAttachment("a", PendingAttachment("content://library/existing", "existing.pdf", 1), existing))
        repeat(7) { index ->
            assertEquals(LibraryAttachmentResult.Added,
                vm.addLibraryAttachment("a", PendingAttachment("content://library/fill-$index", "fill-$index.pdf", 1)))
        }
        val more = listOf(existing) + (1..2).map { LibraryFileHandle.Workspace("origin", "/workspace/inbox/new-$it.pdf") }
        val plan = vm.planLibraryAttachments("a", more)!!
        assertEquals(1, plan.duplicates)
        assertEquals(listOf(more[1]), plan.accepted)
        assertEquals(1, plan.overLimit)
    }

    @Test fun libraryBatchCommitRechecksCapacityAndReleasesRejectedCopies() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        repeat(8) { index ->
            vm.addLibraryAttachment("a", PendingAttachment("content://library/fill-$index", "fill-$index.pdf", 1))
        }
        val first = LibraryFileHandle.Workspace("origin", "/workspace/inbox/first.pdf")
        val second = LibraryFileHandle.Workspace("origin", "/workspace/inbox/second.pdf")
        val plan = vm.planLibraryAttachments("a", listOf(first, second))!!
        assertEquals(1, plan.accepted.size)
        // The last slot was taken during the copy: check again when merging.
        vm.addLibraryAttachment("a", PendingAttachment("content://other/last", "last.pdf", 1))
        val released = mutableListOf<String>()
        val staged = listOf(first, second).mapIndexed { index, source ->
            LibraryStaged(PendingAttachment("content://library/$index", "$index.pdf", 1), source) { released += "$index" }
        }
        val result = vm.addLibraryAttachments("a", staged, plan.overLimit)
        assertEquals(0, result.added)
        assertEquals(2, result.full)
        assertEquals(setOf("0", "1"), released.toSet())
        assertEquals(9, vm.ui.value.attachments.size)
    }

    @Test fun libraryBatchCommitSkipsDuplicatesAndReleasesTheirCopies() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        val source = LibraryFileHandle.Workspace("origin", "/workspace/inbox/a.pdf")
        vm.addLibraryAttachment("a", PendingAttachment("content://library/existing", "a.pdf", 1), source)
        var released = 0
        val result = vm.addLibraryAttachments("a",
            listOf(LibraryStaged(PendingAttachment("content://library/copy", "a.pdf", 1), source) { released++ }))
        assertEquals(0, result.added)
        assertEquals(1, result.duplicates)
        assertEquals(1, released)
    }

    @Test fun libraryBatchReleasesEverythingWhenTargetIsGone() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        val source = LibraryFileHandle.Workspace("origin", "/workspace/inbox/a.pdf")
        assertNotNull(vm.planLibraryAttachments("a", listOf(source)))
        vm.deleteConversation("a")
        var released = 0
        val result = vm.addLibraryAttachments("a",
            listOf(LibraryStaged(PendingAttachment("content://library/a", "a.pdf", 1), source) { released++ }), 0)
        assertTrue(result.unavailable)
        assertEquals(1, released)
    }

    @Test fun libraryBatchCopiesAreReleasedWhenRemoved() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true))
        runCurrent()
        vm.openConversation("a")
        val source = LibraryFileHandle.Workspace("origin", "/workspace/inbox/a.pdf")
        var released = 0
        val item = PendingAttachment("content://library/a", "a.pdf", 1)
        val result = vm.addLibraryAttachments("a", listOf(LibraryStaged(item, source) { released++ }))
        assertEquals(1, result.added)
        assertEquals(0, released)
        vm.removeAttachment(item.uri)
        assertEquals(1, released)
    }

    @Test fun failedAttachmentImportKeepsTheComposerDraft() = runTest {
        var result = ImportResult(emptyList(), listOf("a.pdf"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true), importAttachments = { _, _ -> result }, followUps = followUpFlow)
        runCurrent()
        vm.attach(listOf("content://a.pdf"))
        runCurrent()
        assertTrue(vm.send("", ok))
        runCurrent()
        assertEquals(1, vm.ui.value.attachments.size)
        assertTrue(calls.isEmpty())
        vm.removeAttachment("content://a.pdf")
        assertTrue(vm.send("first task", ok))
        assertEquals(listOf("start:first task"), calls)
    }

    @Test fun attachmentSendInterruptedBySwitchRetainsTheOriginalDraftWithoutSendingInAnotherChat() = runTest {
        val imported = CompletableDeferred<ImportResult>()
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            parallelFlag = { true }, sandboxReady = MutableStateFlow(true), importAttachments = { _, _ -> imported.await() })
        runCurrent()
        vm.openConversation("a")
        vm.input("A with file")
        vm.attach(listOf("content://a.pdf"))
        runCurrent()
        assertTrue(vm.send(vm.ui.value.input, ok))
        vm.openConversation("b")
        vm.input("B untouched")
        imported.complete(ImportResult(emptyList(), listOf("a.pdf")))
        runCurrent()
        assertEquals("B untouched", vm.ui.value.input)
        assertTrue(calls.none { it.startsWith("start:") })
        vm.openConversation("a")
        assertEquals("A with file", vm.ui.value.input)
        assertFalse(vm.ui.value.importing)
        assertEquals(1, vm.ui.value.attachments.size)
    }

    @Test fun androidSavedStateRestoresTextsButDoesNotOverwriteLiveDrafts() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = vm(store)
        vm.openConversation("a")
        vm.input("A")
        vm.openConversation("b")
        vm.input("B")
        val saved = vm.saveDraftTexts()
        vm.input("newer B")
        vm.restoreDraftTexts(saved)
        assertEquals("newer B", vm.ui.value.input)
        val restored = vm(store)
        restored.restoreDraftTexts(saved)
        assertEquals("b", restored.ui.value.conversationId)
        assertEquals("B", restored.ui.value.input)
        restored.openConversation("a")
        assertEquals("A", restored.ui.value.input)
    }

    @Test fun consecutiveSharesRetainEditedTextAndPrivateImagesInTheirOwnConversations() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val shared = SharedDraftStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, sharedDrafts = shared)
        runCurrent()
        shared.attachmentFile("one.jpg")!!.writeBytes(byteArrayOf(1))
        val image = SharedDraftAttachment("one.jpg", "one.jpg", 1)
        vm.openSharedDraft(SharedDraft("", "first share", image))
        val first = vm.ui.value.conversationId!!
        vm.input("edited share")
        vm.openSharedDraft(SharedDraft("", "second share"))
        val second = vm.ui.value.conversationId!!
        vm.openConversation(first)
        assertEquals("edited share", vm.ui.value.input)
        assertEquals("one.jpg", vm.ui.value.attachments.single().name)
        assertTrue(shared.attachmentFile("one.jpg")!!.exists())
        vm.openConversation(second)
        assertEquals("second share", vm.ui.value.input)
        vm.deleteConversation(first)
        assertFalse(shared.attachmentFile("one.jpg")!!.exists())
        assertEquals("second share", vm.ui.value.input)
    }

    @Test fun clearingSharedTextBeforeSwitchDoesNotRestoreTheOldShareOnRestart() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val shared = SharedDraftStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, sharedDrafts = shared)
        runCurrent()
        vm.openSharedDraft(SharedDraft("", "clear me"))
        val id = vm.ui.value.conversationId!!
        vm.input("")
        vm.newConversation()
        assertTrue(shared.readAll().isEmpty())
        val restored = ChatViewModel(backgroundScope, state, stage, actions, store, sharedDrafts = shared)
        runCurrent()
        restored.openConversation(id)
        assertEquals("", restored.ui.value.input)
        assertNull(restored.ui.value.sharedDraft)
    }

    @Test fun blocksWhenPrerequisiteMissing() = runTest {
        val vm = vm()
        val check = Prerequisites.check(ready.copy(accessibility = AccessibilityState.Off), hasMainModel = false)
        assertFalse(vm.send("Check the weather", check))
        assertTrue(calls.isEmpty())
        // Accessibility is needed only when operating phone apps and does not block a task; the only blocker is having no model
        assertEquals(listOf(Problem.NoModel), vm.ui.value.blocked)
        assertTrue(vm.ui.value.exchanges.isEmpty())

        // Notifications being off does not count as blocking
        assertTrue(vm.send("Check the weather", Prerequisites.check(ready.copy(notificationsAllowed = false), hasMainModel = true)))
        assertNull(vm.ui.value.blocked)
        assertEquals(listOf("start:Check the weather"), calls)
    }

    @Test fun showsStepsFromState() = runTest {
        val vm = vm()
        vm.send("Open Settings and check the battery", ok)
        emit(TaskState.Running(0, "Getting ready"))
        assertTrue(vm.ui.value.exchanges.single().steps.isEmpty())

        emit(TaskState.Running(1, ""))
        var steps = vm.ui.value.exchanges.single().steps
        assertTrue(steps.isEmpty())
        assertEquals("Working", liveLine(vm.ui.value.exchanges.single()))

        // A tool was chosen but not yet done: do not list a row by tool name, wait until it is actually done and then list it
        emit(TaskState.Running(1, "Opening Settings first", "phone_launch_app"))
        assertTrue(vm.ui.value.exchanges.single().steps.isEmpty())
        did(1, "act", "phone_launch_app", "com.chat", "place_changed")
        steps = vm.ui.value.exchanges.single().steps
        assertEquals(StepRow(1, "Open app · Chat", "", StepState.Run), steps.single())
        assertEquals("Open app · Chat", liveLine(vm.ui.value.exchanges.single()))

        // Reading: "Look at screen" does not appear; consecutive reads of the same place merge into one row; reads of an unknown place are not listed
        emit(TaskState.Running(2, "Opening Settings first"))
        emit(TaskState.Running(2, "phone_observe", "phone_observe"))
        did(2, "observe", "phone_observe", "com.chat", title = "Chat list")
        did(2, "observe", "phone_diagnose", "com.chat", title = "Chat list")
        did(2, "observe", "phone_observe", null)
        steps = vm.ui.value.exchanges.single().steps
        assertEquals(listOf("Open app · Chat", "Viewed Chat list in Chat"), steps.map { it.text })
        assertEquals(listOf(StepState.Ok, StepState.Run), steps.map { it.state })

        emit(TaskState.WaitingTakeover("captcha", "A slider captcha appeared"))
        val ex = vm.ui.value.exchanges.single()
        assertEquals(StepState.Wait, ex.steps.last().state)
        assertEquals("Needs you", liveLine(ex))
        assertEquals(ExchangeStatus.NeedsTakeover("captcha", "A slider captcha appeared"), ex.status)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)

        vm.takeOver()
        assertEquals("takeOver", calls.last())
    }

    /** Calling an external connector through MCP: while running, say which one is being called; when done, a separate row shows the configured connector name, and a failure also shows which connector it was. */
    @Test fun mcpConnectorNamedOnLiveLineAndSteps() = runTest {
        val vm = vm()
        vm.send("Look up the team notes", ok)
        emit(TaskState.Running(1, "Looking in the notes", mcpConnector = "Team notes"))
        assertEquals("Calling Team notes via MCP…", liveLine(vm.ui.value.exchanges.single()))

        acts.value = acts.value + RunEvent.Activity(0, 1, "act", "mcp_demo__search", null, "completed", mcpConnector = "Team notes")
        runCurrent()
        acts.value = acts.value + RunEvent.Activity(0, 2, "act", "mcp_demo__search", null, "some_error", failed = true, mcpConnector = "Team notes")
        runCurrent()
        emit(TaskState.Succeeded("Found it"))
        val steps = vm.ui.value.exchanges.single().steps
        assertEquals(StepRow(1, "Called Team notes via MCP", "", StepState.Ok), steps[0])
        assertEquals(StepRow(2, "Called Team notes via MCP", tr(R.string.step_failed), StepState.Ok), steps[1])
        // Error codes are not shown to people
        assertFalse(steps.joinToString().contains("some_error") || steps.joinToString().contains("mcp_demo"))
    }

    @Test fun paymentTakeoverCarriesDetailsAndCanBeSkipped() = runTest {
        val vm = vm()
        vm.send("Buy a coffee", ok)
        emit(TaskState.WaitingTakeover("payment", "Please pay", item = "Large latte", amount = "¥18", address = "Company front desk"))
        assertEquals(
            ExchangeStatus.NeedsTakeover("payment", "Please pay", "Large latte", "¥18", "Company front desk"),
            vm.ui.value.exchanges.single().status,
        )
        vm.skip()
        assertEquals("skip", calls.last())
    }

    // The answer is shown as it is; the source is not split out of the answer, it comes from the copy the code recorded in the run record
    @Test fun finalAnswerShownAsIs() = runTest {
        val vm = vm()
        vm.send("How much battery is left", ok)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        did(1, "observe", "phone_observe", "com.chat")
        emit(TaskState.Running(2, "phone_observe")) // Ended while the next step was still waiting for the model: this row is not kept
        emit(TaskState.Succeeded("Battery 86%, charging. Source: Settings › Battery"))
        val ex = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Done("Battery 86%, charging. Source: Settings › Battery", null), ex.status)
        assertEquals(listOf(StepRow(1, "Viewed Chat", "", StepState.Ok)), ex.steps)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)

        assertEquals("No supporting section" to null, splitEvidence("No supporting section"))
        // Format in old records (conversation files): the last line on its own starts with "Evidence:" and is still split out as before
        assertEquals("Brightness set to 50%.\nAuto-brightness is off." to "The brightness slider on the Settings › Display page shows 50%, and auto-brightness is off",
            splitEvidence("Brightness set to 50%.\nAuto-brightness is off.\nEvidence: The brightness slider on the Settings › Display page shows 50%, and auto-brightness is off"))
        assertEquals("Conclusion." to "from the first search result", splitEvidence("Conclusion. Evidence: from the first search result"))
    }

    /** Every step carries the action it actually did: open the step to see which tool was used, on what, and the result. */
    @Test fun eachStepCarriesWhatItActuallyDid() = runTest {
        val vm = vm()
        vm.send("Open Settings and check the battery", ok)
        emit(TaskState.Running(0, "Getting ready"))
        did(1, "act", "phone_tap", "com.chat", "changed")
        did(1, "act", "phone_type_text", "com.other", "unknown_code", failed = true)
        val ex = vm.ui.value.exchanges.single()
        assertEquals(
            listOf(
                // Uses the tool's wording in the interface, without the tool name
                StepAction("Tap", "Chat", "changed", false),
                StepAction("Type text", "com.other", "unknown_code", true),
            ),
            ex.stepActions.getValue(1),
        )
        // Only attached to the step that has an action
        assertEquals(setOf(1), ex.stepActions.keys)
        // After opening, one line per item: what was done · on what · result; error codes are not shown to people, it says "didn't work"
        val lines = ex.stepActions.getValue(1).map(ChatCopy::actionLine)
        assertEquals("Tap · Chat · ${tr(R.string.result_effective)}", lines[0])
        assertEquals("Type text · com.other · ${tr(R.string.step_failed)}", lines[1])
        lines.forEach { assertFalse(it, it.contains("phone_") || it.contains("unknown_code")) }
    }

    @Test fun unverifiedIsMarkedOnTheResult() = runTest {
        val vm = vm()
        vm.send("Check the balance", ok)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        emit(TaskState.Succeeded("Balance is 10 dollars", verified = false, note = "The result page is protected from screenshots by the system"))
        val ex = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Done("Balance is 10 dollars", null, verified = false, note = "The result page is protected from screenshots by the system"), ex.status)
        assertEquals("Done, but couldn’t verify: The result page is protected from screenshots by the system", (ex.status as ExchangeStatus.Done).unverifiedLine)
        assertEquals(PipMode.Done, vm.ui.value.pip.mode)

        vm.send("Check again", ok)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        emit(TaskState.Succeeded("Balance is 10 dollars"))
        assertNull((vm.ui.value.exchanges.last().status as ExchangeStatus.Done).unverifiedLine)
    }

    @Test fun liveLineUsesTheModelsReason() = runTest {
        var now = 1_000L
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen, clock = { now },
            activities = acts).also { runCurrent() }
        vm.send("Find trains from Shanghai to Hangzhou", ok)
        emit(TaskState.Running(1, "", "phone_launch_app", reason = "Open 12306"))
        did(1, "act", "phone_launch_app", "cn.railway")
        screen.value = true
        runCurrent()
        var ex = vm.ui.value.exchanges.single()
        assertEquals(StepRow(1, "Open app · cn.railway", "", StepState.Run, "Open 12306"), ex.steps.single())
        assertEquals("Open 12306", liveLine(ex))
        assertTrue(vm.ui.value.operatingPhone)

        // While a model request is in flight a neutral state is shown, no new step is invented.
        emit(TaskState.Running(2, ""))
        ex = vm.ui.value.exchanges.single()
        assertEquals(1, ex.steps.size)
        assertEquals("Working", liveLine(ex))

        emit(TaskState.Running(2, "", "phone_tap", reason = "Searching 12306 for trains from Shanghai to Hangzhou"))
        assertEquals("Searching 12306 for trains from Shanghai to Hangzhou", liveLine(vm.ui.value.exchanges.single()))
        did(2, "act", "phone_tap", "cn.railway", "changed")

        // Waiting for unlock does not count as operating in the background
        emit(TaskState.Held(TaskGate.LOCKED))
        assertFalse(vm.ui.value.operatingPhone)

        emit(TaskState.Running(3, "Verifying the result", reason = "Verifying the result"))
        did(3, "observe", "phone_observe", "cn.railway", title = "Search results")
        now = 81_000L
        emit(TaskState.Succeeded("3 trains found\nEvidence:12306 results page"))
        ex = vm.ui.value.exchanges.single()
        assertEquals(80_000L, ex.elapsedMs)
        assertFalse(vm.ui.value.operatingPhone)
    }

    /** Top-bar subtitle "Working in ...": the app of the latest thing that has a target (package name changed to the App name). */
    @Test fun livePlaceIsTheLatestTargetedApp() = runTest {
        val vm = vm()
        vm.send("Look at the chat", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        assertNull(vm.livePlace(vm.ui.value.exchanges.single()))
        did(1, "act", "phone_launch_app", "com.chat")
        did(2, "act", "phone_wait", null)
        val ex = vm.ui.value.exchanges.single()
        assertEquals("Chat", vm.livePlace(ex))
        assertEquals("Working in Chat" to ChatCopy.Tone.Accent, ChatCopy.subtitle(ex, vm.livePlace(ex)))
    }

    // The progress note written along with the call takes priority over the purpose given in the call
    @Test fun liveLinePrefersNarration() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder())).also { runCurrent() }
        vm.send("Check train times", ok)
        emit(TaskState.Running(1, "Opening 12306 first", "phone_launch_app", reason = "Open 12306", narration = "Opening 12306 first"))
        assertEquals("Opening 12306 first", liveLine(vm.ui.value.exchanges.single()))
        emit(TaskState.Running(2, "", "phone_tap", reason = "Tap search"))
        assertEquals("Tap search", liveLine(vm.ui.value.exchanges.single()))
    }

    @Test fun streamedTextIsVisibleDuringRequestAndClearedAtCompletion() = runTest {
        val vm = vm()
        vm.send("Explain this concept", ok)
        emit(TaskState.Running(1, "", preview = "First paragraph"))
        var ex = vm.ui.value.exchanges.single()
        assertEquals("First paragraph", ex.draft)
        assertTrue(ex.steps.isEmpty())
        assertEquals("Working", liveLine(ex))

        emit(TaskState.Running(1, "", preview = "First paragraph and second paragraph"))
        assertEquals("First paragraph and second paragraph", vm.ui.value.exchanges.single().draft)

        emit(TaskState.Succeeded("Full reply"))
        ex = vm.ui.value.exchanges.single()
        assertNull(ex.draft)
        assertEquals(ExchangeStatus.Done("Full reply", null), ex.status)
    }

    // Items still not matched after one retry: listed one by one on the result card, no green tick
    @Test fun unconfirmedItemsAreListedOnTheCard() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder())).also { runCurrent() }
        vm.send("Check the price", ok)
        emit(TaskState.Running(1, "", "phone_observe"))
        emit(TaskState.Succeeded("Coffee beans ¥79", verified = false, note = "Not confirmed: 79", unconfirmed = listOf("79")))
        val done = vm.ui.value.exchanges.single().status as ExchangeStatus.Done
        assertEquals("Coffee beans ¥79", done.answer)
        assertNull(done.evidence)
        assertEquals("Couldn’t confirm: 79", done.unverifiedLine)
    }

    @Test fun phoneHintOnlyWhileTheScreenIsOpen() = runTest {
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        vm.send("Work out 1+1", ok)
        emit(TaskState.Running(1, "", "run_command"))
        // No screen was ever opened (a task on files, web pages or plain chat): it does not say it is operating the phone in the background
        assertFalse(vm.ui.value.operatingPhone)
        screen.value = true
        runCurrent()
        assertTrue(vm.ui.value.operatingPhone)
        emit(TaskState.Succeeded("2"))
        assertFalse(vm.ui.value.operatingPhone)
    }

    @Test fun answerPartsPrefersAStructuredEvidence() {
        assertEquals("Battery 86%" to "Settings › Battery", answerParts("Battery 86%\nEvidence:Settings › Battery"))
        assertEquals("Battery 86%" to "Battery page", answerParts("Battery 86% ", evidence = " Battery page "))
        assertEquals("Battery 86%\nEvidence:Settings › Battery" to "Battery page", answerParts("Battery 86%\nEvidence:Settings › Battery", evidence = "Battery page"))
        // An empty one is split from the answer as before
        assertEquals("Battery 86%" to "Settings › Battery", answerParts("Battery 86%\nEvidence:Settings › Battery", evidence = " "))
        assertEquals("Nothing to cite" to null, answerParts("Nothing to cite"))
    }

    // New records: the source is found by the code in the evidence ledger (sources event) and listed one by one, and the picture is the step of those reads
    @Test fun evidenceSourceUsesRecordedSources() {
        val events = listOf(
            RunEvent.Media(1, 1, 1, "com.chat"),
            RunEvent.Media(2, 2, 3, "Site www.12306.cn"),
            RunEvent.Sources(3, listOf(
                com.ganguydhrubo.aira.core.safety.verify.AnswerSource(1, "screen", "com.chat", null, 1, listOf(1)),
                com.ganguydhrubo.aira.core.safety.verify.AnswerSource(4, "web", "https://www.12306.cn/index", "Train search", 3, emptyList()),
            )),
        )
        val source = evidenceSource(events) { if (it == "com.chat") "Chat" else it }
        assertEquals(EvidenceSource("www.12306.cn", listOf(1), listOf("Step 1 · Chat", "Step 3 · www.12306.cn · Train search")), source)
        assertEquals("Source · www.12306.cn · 1 screenshot", sourceLabel(source))
    }

    @Test fun evidenceSourceIsTheLastSavedScreen() {
        val events = listOf(
            RunEvent.Media(1, 1, 1, "com.chat"),
            RunEvent.Media(2, 2, 3, "Site www.12306.cn"),
            RunEvent.Media(3, 3, 3, null),
        )
        val source = evidenceSource(events) { if (it == "com.chat") "Chat" else it }
        assertEquals(EvidenceSource("www.12306.cn", listOf(2, 3)), source)
        assertEquals("Source · www.12306.cn · 2 screenshots", sourceLabel(source))
        assertEquals(EvidenceSource("Chat", listOf(1)), evidenceSource(events.take(1)) { if (it == "com.chat") "Chat" else it })
        // With no screenshot (a task on files or plain chat) or when nothing was fetched yet, it only says "Source"
        assertEquals(EvidenceSource(null, emptyList()), evidenceSource(emptyList()))
        assertEquals("Source", sourceLabel(EvidenceSource(null, emptyList())))
        assertEquals("Source", sourceLabel(null))
    }

    @Test fun livePreviewVisibleOnlyWhileRunning() = runTest {
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        assertFalse(vm.ui.value.pip.visible)
        vm.send("Task", ok)
        emit(TaskState.Running(1, "", null))
        screen.value = true
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.Running, vm.ui.value.pip.mode)

        emit(TaskState.Succeeded("Done"))
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.Done, vm.ui.value.pip.mode)
        advanceTimeBy(ChatViewModel.DONE_LINGER_MS + 1)
        runCurrent()
        assertFalse(vm.ui.value.pip.visible)

        screen.value = false
        runCurrent()
        vm.send("Once more", ok)
        emit(TaskState.Running(1, "", null))
        screen.value = true
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        emit(TaskState.Failed("Something went wrong", FailKind.GaveUp))
        assertFalse(vm.ui.value.pip.visible)
    }

    @Test fun pipOnlyOnceTheTaskHasAScreen() = runTest {
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        vm.send("Open Settings and check the Android version", ok)
        assertFalse(vm.ui.value.pip.visible)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        assertFalse(vm.ui.value.pip.visible)
        vm.expandPip()
        assertFalse(vm.ui.value.pip.expanded)
        // A question before opening an app is only in the chat card
        emit(TaskState.WaitingInput("Which one?", null))
        assertFalse(vm.ui.value.pip.visible)
        emit(TaskState.Running(2, "phone_launch_app", "phone_launch_app"))

        screen.value = true // The first phone_launch_app created the screen
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.Running, vm.ui.value.pip.mode)
        // After a screen was opened, a takeover needs your attention as usual
        emit(TaskState.WaitingTakeover("login", "Login needed"))
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.NeedsYou, vm.ui.value.pip.mode)

        // At the end the screen is removed first and then the end is reported: it is still shown for the few seconds it lingers after finishing
        screen.value = false
        runCurrent()
        emit(TaskState.Succeeded("Android 14\nEvidence:About phone page"))
        assertTrue(vm.ui.value.pip.visible)
        assertEquals(PipMode.Done, vm.ui.value.pip.mode)
    }

    @Test fun chatOnlyTaskNeverShowsPip() = runTest {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = MutableStateFlow(false)).also { runCurrent() }
        vm.send("Hello", ok)
        emit(TaskState.Running(1, "phone_observe", "phone_observe"))
        emit(TaskState.Running(2, ""))
        emit(TaskState.Succeeded("Hello!", verified = false, reviewed = false))
        assertFalse(vm.ui.value.pip.visible)
        val done = vm.ui.value.exchanges.single().status as ExchangeStatus.Done
        assertEquals(ExchangeStatus.Done("Hello!", null, verified = false, reviewed = false), done)
        // A chat where nothing was checked: no label
        assertNull(done.unverifiedLine)
    }

    @Test fun pipSnapsToNearestCorner() {
        val b = PipPhysics.Bounds(1080f, 2400f, 200f, 420f, margin = 30f, top = 300f, bottom = 250f)
        assertEquals(850f to 330f, b.position(Corner.TopEnd))
        assertEquals(30f to 1700f, b.position(Corner.BottomStart))
        // Resting near the top right with no velocity: back to the top right
        assertEquals(Corner.TopEnd, PipPhysics.snapCorner(700f, 500f, 0f, 0f, b))
        // Flung down from the same position: the projected landing is in the lower half of the screen
        assertEquals(Corner.BottomEnd, PipPhysics.snapCorner(700f, 500f, 0f, 2500f, b))
        // Flung to the lower left
        assertEquals(Corner.BottomStart, PipPhysics.snapCorner(700f, 500f, -2000f, 2500f, b))
        assertEquals(499f, PipPhysics.project(1000f), 0.01f)
        // Window too short (for example the keyboard is up): it does not go under the top bar, and the lower corners fall back to the same as the upper ones
        val short = b.copy(height = 900f)
        assertEquals(30f to 330f, short.position(Corner.BottomStart))

        // Critical damping: converges to the target without overshooting
        val spring = PipPhysics.Spring()
        var m = PipPhysics.Motion(0f, 0f)
        var max = 0f
        repeat(120) {
            m = spring.step(m, 100f, 1f / 60)
            max = maxOf(max, m.position)
        }
        assertTrue(spring.settled(m, 100f))
        assertTrue("overshoot $max", max <= 100.5f)
    }

    @Test fun pipAutoExpandsWhenNeedsUser() = runTest {
        val screen = MutableStateFlow(false)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen).also { runCurrent() }
        vm.send("Task", ok)
        emit(TaskState.Running(1, "", null))
        screen.value = true
        runCurrent()
        assertFalse(vm.ui.value.pip.expanded)

        emit(TaskState.WaitingTakeover("login", "Login needed"))
        assertTrue(vm.ui.value.pip.expanded)
        assertEquals(PipMode.NeedsYou, vm.ui.value.pip.mode)

        vm.collapsePip()
        assertFalse(vm.ui.value.pip.expanded)
        stage.value = Takeover.Stage.HandedOver
        runCurrent()
        assertFalse(vm.ui.value.pip.expanded) // It does not pop open again within the same wait
        assertEquals(Takeover.Stage.HandedOver, vm.ui.value.takeoverStage)

        emit(TaskState.Running(2, "", null))
        assertFalse(vm.ui.value.pip.expanded)
        // Only a takeover expands automatically: when a question is asked the input box and options must stay in view
        emit(TaskState.WaitingInput("Which one to pick?", listOf("A", "B")))
        assertFalse(vm.ui.value.pip.expanded)
        assertEquals(PipMode.NeedsYou, vm.ui.value.pip.mode)
        assertEquals(ComposerMode.Answer, vm.ui.value.composer)
        assertTrue(vm.send("A", ok))
        assertEquals("answer:A", calls.last())
    }

    @Test fun sharedDraftIsFreshPersistentAndNeverRunsBeforeExplicitSend() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, conversations, sharedDrafts = drafts)
        runCurrent()

        assertTrue(vm.openSharedDraft(SharedDraft("", "https://example.com")))
        val first = vm.ui.value.conversationId!!
        assertEquals("https://example.com", vm.ui.value.sharedDraft?.text)
        assertEquals(CurrentChat.Open(first), conversations.currentChat())
        assertTrue(conversations.list().isEmpty())
        assertTrue(calls.isEmpty())

        // Sharing the same text again is also another new conversation, and two empty conversation records are not left behind.
        assertTrue(vm.openSharedDraft(SharedDraft("", "https://example.com")))
        val second = vm.ui.value.conversationId!!
        assertTrue(first != second)
        assertEquals(second, drafts.read()?.conversationId)
        assertTrue(conversations.list().isEmpty())
        assertTrue(calls.isEmpty())

        // After a process rebuild only the copy matching the current conversation is restored, still without executing.
        val restored = ChatViewModel(backgroundScope, state, stage, actions, conversations, sharedDrafts = drafts)
        runCurrent()
        assertEquals(second, restored.ui.value.conversationId)
        assertEquals("https://example.com", restored.ui.value.sharedDraft?.text)
        assertTrue(calls.isEmpty())

        assertTrue(restored.send("https://example.com", ok))
        assertEquals(listOf("start:https://example.com"), calls)
        assertEquals(listOf(first), drafts.readAll().map { it.conversationId })
    }

    @Test fun restoringSharedDraftKeepsAlreadyReadAttachmentCapability() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        val initial = ChatViewModel(backgroundScope, state, stage, actions, conversations, sharedDrafts = drafts).also { runCurrent() }
        assertTrue(initial.openSharedDraft(SharedDraft("", "Shared draft")))

        // On a real device the main thread takes the initial value of sandboxReady at once and then restores the draft; the restore must not overwrite the capability already read.
        val immediate = kotlinx.coroutines.CoroutineScope(
            backgroundScope.coroutineContext + kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler),
        )
        val restored = ChatViewModel(
            immediate, state, stage, actions, conversations,
            sandboxReady = MutableStateFlow(true), sharedDrafts = drafts,
        )
        assertEquals("Shared draft", restored.ui.value.sharedDraft?.text)
        assertTrue(restored.ui.value.attachEnabled)
    }

    @Test fun sharedDraftImageUsesTheExistingAttachmentImportAndSendPath() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        drafts.attachmentFile("shared.jpg")!!.writeBytes(byteArrayOf(1, 2, 3))
        val imported = mutableListOf<List<String>>()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, conversations,
            sharedDrafts = drafts,
            sharedDraftUri = { "content://aira.shared/${it.fileName}" },
            importAttachments = { _, uris ->
                imported += uris
                ImportResult(listOf("/workspace/inbox/photo.jpg" to 3L), emptyList())
            },
        )
        runCurrent()
        val image = SharedDraftAttachment("shared.jpg", "photo.jpg", 3)
        assertTrue(vm.openSharedDraft(SharedDraft("", "Describe this picture", image)))
        assertEquals(PendingAttachment("content://aira.shared/shared.jpg", "photo.jpg", 3, photo = true),
            vm.ui.value.attachments.single())
        assertTrue(imported.isEmpty())
        assertTrue(calls.isEmpty())

        assertTrue(vm.send("Describe this picture", ok))
        runCurrent()
        assertEquals(listOf(listOf("content://aira.shared/shared.jpg")), imported)
        assertEquals(listOf("start:Describe this picture\n" + AttachmentLines.line("/workspace/inbox/photo.jpg", "3 B")), calls)
        assertNull(drafts.read())
        assertFalse(drafts.attachmentFile("shared.jpg")!!.exists())
    }

    @Test fun sharedDocumentRestoresAsAFileAndSurvivesAFailedSend() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        val document = SharedDraftAttachment("unique.pdf", "weekly-report.pdf", 3, photo = false)
        val file = drafts.attachmentFile(document.fileName)!!
        file.writeBytes(byteArrayOf(1, 2, 3))
        val initial = ChatViewModel(backgroundScope, state, stage, actions, conversations, sharedDrafts = drafts)
        runCurrent()
        assertTrue(initial.openSharedDraft(SharedDraft("", "", document)))

        val pending = PendingAttachment("content://aira.shared/unique.pdf", "weekly-report.pdf", 3, photo = false)
        var attempts = 0
        val restored = ChatViewModel(
            backgroundScope, state, stage, actions, conversations, sharedDrafts = drafts,
            sharedDraftUri = { "content://aira.shared/${it.fileName}" },
            importAttachments = { _, uris ->
                assertEquals(listOf(pending.uri), uris)
                if (++attempts == 1) ImportResult(emptyList(), listOf(document.name))
                else ImportResult(listOf("/workspace/inbox/weekly-report.pdf" to document.size), emptyList())
            },
        )
        runCurrent()
        assertEquals(listOf(pending), restored.ui.value.attachments)
        assertEquals(0, attempts)
        assertTrue(calls.isEmpty())

        assertTrue(restored.send("", ok))
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals(document, drafts.read()?.attachment)
        assertEquals(listOf(pending), restored.ui.value.attachments)

        assertTrue(restored.send("", ok))
        runCurrent()
        assertEquals(listOf("start:" + AttachmentLines.line("/workspace/inbox/weekly-report.pdf", "3 B")), calls)
        assertNull(drafts.read())
        assertFalse(file.exists())
    }

    @Test fun olderAttachmentImportCannotClearANewerSharedDraft() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        drafts.attachmentFile("first.jpg")!!.writeBytes(byteArrayOf(1))
        drafts.attachmentFile("second.jpg")!!.writeBytes(byteArrayOf(2))
        val releaseImport = CompletableDeferred<Unit>()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, conversations,
            sharedDrafts = drafts,
            sharedDraftUri = { "content://aira.shared/${it.fileName}" },
            importAttachments = { _, _ ->
                releaseImport.await()
                com.ganguydhrubo.aira.cap.sandbox.ImportResult(listOf("/workspace/inbox/first.jpg" to 1L), emptyList())
            },
        )
        runCurrent()
        val first = SharedDraftAttachment("first.jpg", "first.jpg", 1)
        assertTrue(vm.openSharedDraft(SharedDraft("", "First copy", first)))
        val firstId = vm.ui.value.conversationId
        assertTrue(vm.send("First copy", ok))
        assertTrue(vm.ui.value.importing)

        val second = SharedDraftAttachment("second.jpg", "second.jpg", 1)
        assertTrue(vm.openSharedDraft(SharedDraft("", "", second)))
        val secondId = vm.ui.value.conversationId
        releaseImport.complete(Unit)
        runCurrent()
        assertEquals(secondId, vm.ui.value.conversationId)
        assertEquals(second, vm.ui.value.sharedDraft?.attachment)
        assertEquals(listOf("content://aira.shared/second.jpg"), vm.ui.value.attachments.map { it.uri })
        assertTrue(calls.isEmpty())

        // A picture-only draft disappears completely once the picture is removed, leaving no blank share metadata.
        vm.removeAttachment("content://aira.shared/second.jpg")
        assertNull(vm.ui.value.sharedDraft)
        assertTrue(vm.ui.value.attachments.isEmpty())
        assertEquals(listOf(firstId), drafts.readAll().map { it.conversationId })
        assertTrue(drafts.attachmentFile("first.jpg")!!.exists())
        assertFalse(drafts.attachmentFile("second.jpg")!!.exists())
    }

    @Test fun inactiveSharedDraftDoesNotReplaceAnotherCurrentConversation() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, conversations, sharedDrafts = drafts)
        runCurrent()
        assertTrue(vm.openSharedDraft(SharedDraft("", "draft")))
        assertFalse(vm.openSharedDraft(SharedDraft("", " ")))
        assertEquals("draft", vm.ui.value.sharedDraft?.text)

        conversations.setCurrent(CurrentChat.Fresh)
        val recreated = ChatViewModel(backgroundScope, state, stage, actions, conversations, sharedDrafts = drafts)
        runCurrent()
        assertNull(recreated.ui.value.conversationId)
        assertNull(recreated.ui.value.sharedDraft)
        assertEquals("draft", drafts.read()?.text)
        assertTrue(calls.isEmpty())
    }

    @Test fun shareDuringPendingStartHandsOffOnlyTheOldTask() = runTest {
        val busy = MutableStateFlow(true)
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, conversations, busy, sharedDrafts = drafts)
        runCurrent()
        assertTrue(vm.send("Original task", ok))
        runCurrent()
        assertTrue(calls.isEmpty())
        val old = vm.ui.value.conversationId!!

        assertTrue(vm.openSharedDraft(SharedDraft("", "New draft")))
        assertEquals(listOf("start:Original task"), calls)
        assertFalse(calls.any { it.startsWith("cancel") })
        assertTrue(old != vm.ui.value.conversationId)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertTrue(vm.ui.value.exchanges.isEmpty())

        // Even if the waiting coroutine later sees the service idle, it must not start the original task again or send the new conversation's words over.
        busy.value = false
        runCurrent()
        assertEquals(listOf("start:Original task"), calls)
        assertTrue(calls.isNotEmpty())
    }

    @Test fun shareInCurrentConversationPrefillsDirectlyAndPreservesHistoryOnRestart() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val existing = conversations.newConversation()
        conversations.append(existing, Turn("Previous question", "Previous answer", "succeeded"))
        val drafts = SharedDraftStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, conversations, sharedDrafts = drafts)
        runCurrent()

        // In an already open conversation with no draft, a background share goes straight into the current conversation, without creating a new one or losing earlier turns.
        vm.openConversation(existing)
        assertEquals(existing, vm.ui.value.conversationId)
        assertEquals(1, vm.ui.value.exchanges.size)
        assertTrue(vm.openSharedDraft(SharedDraft("", "Background shared text"), inCurrentConversation = true))
        assertEquals(existing, vm.ui.value.conversationId)
        assertNull(vm.ui.value.pendingSharedDraft)
        assertEquals("Background shared text", vm.ui.value.input)
        assertEquals("Background shared text", vm.ui.value.sharedDraft?.text)
        assertEquals(1, vm.ui.value.exchanges.size)
        assertEquals("Previous question", vm.ui.value.exchanges.single().goal)

        // Editing the shared text directly in the current conversation without switching conversations is saved to disk live; after a restart the edited text and the existing earlier turns are kept.
        vm.input("Edited shared text")
        val restored = ChatViewModel(backgroundScope, state, stage, actions, conversations, sharedDrafts = drafts)
        runCurrent()
        assertEquals(existing, restored.ui.value.conversationId)
        assertEquals("Edited shared text", restored.ui.value.input)
        assertEquals(listOf("Previous question"), restored.ui.value.exchanges.map { it.goal })
    }

    @Test fun shareInCurrentConversationPromptsWhenDraftExistsAndSupportsReplaceOrCancel() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        drafts.attachmentFile("old.jpg")!!.writeBytes(byteArrayOf(1))
        drafts.attachmentFile("cancelled.jpg")!!.writeBytes(byteArrayOf(2))
        drafts.attachmentFile("replaced.jpg")!!.writeBytes(byteArrayOf(3))
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, conversations,
            sharedDrafts = drafts,
            sharedDraftUri = { "content://aira.shared/${it.fileName}" },
        )
        runCurrent()

        val oldImage = SharedDraftAttachment("old.jpg", "old.jpg", 1)
        assertTrue(vm.openSharedDraft(SharedDraft("", "Existing draft", oldImage), inCurrentConversation = true))
        val currentId = vm.ui.value.conversationId!!
        vm.quote(QuoteMessage.From.Aira, "Quoted reply")

        // A background share arriving when a draft already exists: first held in pendingSharedDraft to wait for the user's choice, the original draft is untouched.
        val cancelledImage = SharedDraftAttachment("cancelled.jpg", "cancelled.jpg", 1)
        assertTrue(vm.openSharedDraft(SharedDraft("", "Share that will be cancelled", cancelledImage), inCurrentConversation = true))
        assertEquals("Share that will be cancelled", vm.ui.value.pendingSharedDraft?.text)
        assertEquals("Existing draft", vm.ui.value.input)
        assertNotNull(vm.ui.value.quote)

        val missingImage = cancelledImage.copy(fileName = "missing.jpg")
        assertFalse(vm.openSharedDraft(SharedDraft("", "Invalid replacement", missingImage), inCurrentConversation = true))
        assertEquals("Share that will be cancelled", vm.ui.value.pendingSharedDraft?.text)
        assertEquals(vm.ui.value.pendingSharedDraft, drafts.readPending())
        assertTrue(drafts.attachmentFile("cancelled.jpg")!!.isFile)

        // Tap "Cancel": keep the original draft and picture, and delete the temporary picture copy of the new share.
        vm.cancelPendingSharedDraft()
        assertNull(vm.ui.value.pendingSharedDraft)
        assertEquals("Existing draft", vm.ui.value.input)
        assertNotNull(vm.ui.value.quote)
        assertTrue(drafts.attachmentFile("old.jpg")!!.exists())
        assertFalse(drafts.attachmentFile("cancelled.jpg")!!.exists())

        // Share again in the background: if the process is recycled and rebuilt while the dialog is up, cleanup does not wrongly delete the pending picture, and "Replace" can still be tapped after the rebuild.
        val replacedImage = SharedDraftAttachment("replaced.jpg", "replaced.jpg", 1)
        assertTrue(vm.openSharedDraft(SharedDraft("", "Share to confirm replacing", replacedImage), inCurrentConversation = true))
        drafts.cleanup()
        assertTrue(drafts.attachmentFile("replaced.jpg")!!.exists())
        val restored = ChatViewModel(
            backgroundScope, state, stage, actions, conversations,
            sharedDrafts = drafts,
            sharedDraftUri = { "content://aira.shared/${it.fileName}" },
        )
        runCurrent()
        assertEquals("Share to confirm replacing", restored.ui.value.pendingSharedDraft?.text)
        assertTrue(restored.confirmPendingSharedDraft())
        assertNull(restored.ui.value.pendingSharedDraft)
        assertEquals(currentId, restored.ui.value.conversationId)
        assertEquals("Share to confirm replacing", restored.ui.value.input)
        assertNull(restored.ui.value.quote)
        assertEquals(listOf("content://aira.shared/replaced.jpg"), restored.ui.value.attachments.map { it.uri })
        assertFalse(drafts.attachmentFile("old.jpg")!!.exists())
        assertTrue(drafts.attachmentFile("replaced.jpg")!!.exists())
    }

    @Test fun shareIntoCurrentConversationDuringAttachmentImportDoesNotPromptOrDeleteImportingFile() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        drafts.attachmentFile("first.jpg")!!.writeBytes(byteArrayOf(1))
        drafts.attachmentFile("second.jpg")!!.writeBytes(byteArrayOf(2))
        val releaseImport = CompletableDeferred<Unit>()
        var firstFileExistedDuringImport = false
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, conversations,
            sharedDrafts = drafts,
            sharedDraftUri = { "content://aira.shared/${it.fileName}" },
            importAttachments = { _, _ ->
                releaseImport.await()
                firstFileExistedDuringImport = drafts.attachmentFile("first.jpg")!!.exists()
                ImportResult(listOf("/workspace/inbox/first.jpg" to 1L), emptyList())
            },
        )
        runCurrent()

        val first = SharedDraftAttachment("first.jpg", "first.jpg", 1)
        assertTrue(vm.openSharedDraft(SharedDraft("", "Look at the picture", first), inCurrentConversation = true))
        assertTrue(vm.send("Look at the picture", ok))
        assertTrue(vm.ui.value.importing)

        // A new share to the same conversation arrives while the previous shared picture is still being imported: no stale replace confirmation is shown, and the first.jpg being imported is not deleted early.
        val second = SharedDraftAttachment("second.jpg", "second.jpg", 1)
        assertTrue(vm.openSharedDraft(SharedDraft("", "Look at the picture", second), inCurrentConversation = true))
        assertNull(vm.ui.value.pendingSharedDraft)
        assertTrue(drafts.attachmentFile("first.jpg")!!.exists())

        releaseImport.complete(Unit)
        runCurrent()
        assertTrue(firstFileExistedDuringImport)
        assertFalse(drafts.attachmentFile("first.jpg")!!.exists())
        assertTrue(drafts.attachmentFile("second.jpg")!!.exists())
        assertEquals("Look at the picture", vm.ui.value.input)
        assertEquals(listOf("content://aira.shared/second.jpg"), vm.ui.value.attachments.map { it.uri })
    }

    @Test fun editingSharedTextDuringImportStillClearsSentAttachmentsAndSharedDraft() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        drafts.attachmentFile("shot.jpg")!!.writeBytes(byteArrayOf(1))
        val releaseImport = CompletableDeferred<Unit>()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, conversations,
            sharedDrafts = drafts,
            sharedDraftUri = { "content://aira.shared/${it.fileName}" },
            importAttachments = { _, _ ->
                releaseImport.await()
                ImportResult(listOf("/workspace/inbox/shot.jpg" to 1L), emptyList())
            },
        )
        runCurrent()

        val shot = SharedDraftAttachment("shot.jpg", "shot.jpg", 1)
        assertTrue(vm.openSharedDraft(SharedDraft("", "Look at the picture", shot), inCurrentConversation = true))
        assertTrue(vm.send("Look at the picture", ok))
        assertTrue(vm.ui.value.importing)

        // Only the text was changed during the import, which does not count as replaced by a new share: the picture already sent must not stay above the input box, and the share draft and picture copy are cleared as usual.
        vm.input("Look at picture edited")
        releaseImport.complete(Unit)
        runCurrent()
        assertTrue(vm.ui.value.attachments.isEmpty())
        assertNull(vm.ui.value.sharedDraft)
        assertNull(drafts.read())
        assertFalse(drafts.attachmentFile("shot.jpg")!!.exists())
    }

    @Test fun multiFileSharedDraftSupportsPartialRemovalOverLimitAndSendingAll() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        drafts.attachmentFile("a.jpg")!!.writeBytes(byteArrayOf(1, 2))
        drafts.attachmentFile("b.pdf")!!.writeBytes(byteArrayOf(3, 4, 5))
        drafts.attachmentFile("c.png")!!.writeBytes(byteArrayOf(6))
        val imported = mutableListOf<List<String>>()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, conversations,
            sharedDrafts = drafts,
            sharedDraftUri = { "content://aira.shared/${it.fileName}" },
            importAttachments = { _, uris ->
                imported += uris
                ImportResult(listOf("/workspace/inbox/a.jpg" to 2L, "/workspace/inbox/c.png" to 1L), emptyList())
            },
        )
        runCurrent()
        val a = SharedDraftAttachment("a.jpg", "a.jpg", 2, photo = true)
        val b = SharedDraftAttachment("b.pdf", "b.pdf", 3, photo = false)
        val c = SharedDraftAttachment("c.png", "c.png", 1, photo = true)
        val failure = com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure(
            "huge.zip", com.ganguydhrubo.aira.cap.sandbox.AttachmentFailureReason.TOO_LARGE,
        )
        assertTrue(vm.openSharedDraft(SharedDraft("", "Look together", listOf(a, b, c)), rejected = listOf(failure), overLimit = 2))
        assertEquals(listOf("a.jpg", "b.pdf", "c.png"), vm.ui.value.attachments.map { it.name })
        assertEquals(listOf(failure), vm.ui.value.rejectedAttachments)
        assertEquals(2, vm.ui.value.overLimit)

        // Remove only the middle attachment: the other two attachments and their disk copies are kept, and can be restored after a restart too.
        vm.removeAttachment("content://aira.shared/b.pdf")
        assertEquals(listOf("a.jpg", "c.png"), vm.ui.value.attachments.map { it.name })
        assertEquals(listOf(a, c), vm.ui.value.sharedDraft?.attachments)
        assertFalse(drafts.attachmentFile("b.pdf")!!.exists())
        assertTrue(drafts.attachmentFile("a.jpg")!!.exists())
        assertTrue(drafts.attachmentFile("c.png")!!.exists())
        assertEquals(listOf(a, c), SharedDraftStore(drafts.attachmentFile("a.jpg")!!.parentFile!!).read()?.attachments)

        // Send the remaining two attachments and clear all the private copies.
        assertTrue(vm.send("Look together", ok))
        runCurrent()
        assertEquals(listOf(listOf("content://aira.shared/a.jpg", "content://aira.shared/c.png")), imported)
        assertEquals(listOf("start:Look together\n" + AttachmentLines.line("/workspace/inbox/a.jpg", "2 B") + "\n" + AttachmentLines.line("/workspace/inbox/c.png", "1 B")), calls)
        assertNull(drafts.read())
        assertFalse(drafts.attachmentFile("a.jpg")!!.exists())
        assertFalse(drafts.attachmentFile("c.png")!!.exists())
    }

    @Test fun multiFilePendingSharePreservesWarningsOnConfirmAndProtectsAllDuringImport() = runTest {
        val conversations = ConversationStore(tmp.newFolder())
        val drafts = SharedDraftStore(tmp.newFolder())
        drafts.attachmentFile("p1.jpg")!!.writeBytes(byteArrayOf(1))
        drafts.attachmentFile("p2.pdf")!!.writeBytes(byteArrayOf(2))
        drafts.attachmentFile("n1.jpg")!!.writeBytes(byteArrayOf(3))
        val releaseImport = CompletableDeferred<Unit>()
        var bothExisted = false
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, conversations,
            sharedDrafts = drafts,
            sharedDraftUri = { "content://aira.shared/${it.fileName}" },
            importAttachments = { _, _ ->
                releaseImport.await()
                bothExisted = drafts.attachmentFile("p1.jpg")!!.exists() && drafts.attachmentFile("p2.pdf")!!.exists()
                ImportResult(listOf("/workspace/inbox/p1.jpg" to 1L, "/workspace/inbox/p2.pdf" to 1L), emptyList())
            },
        )
        runCurrent()
        vm.input("Existing input")

        val p1 = SharedDraftAttachment("p1.jpg", "p1.jpg", 1, photo = true)
        val p2 = SharedDraftAttachment("p2.pdf", "p2.pdf", 1, photo = false)
        val failure = com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure(
            "bad.bin", com.ganguydhrubo.aira.cap.sandbox.AttachmentFailureReason.IO_ERROR,
        )
        assertTrue(vm.openSharedDraft(SharedDraft("", "New multiple pictures", listOf(p1, p2)), inCurrentConversation = true, rejected = listOf(failure), overLimit = 1))
        assertNotNull(vm.ui.value.pendingSharedDraft)
        assertTrue(vm.confirmPendingSharedDraft())
        assertEquals(listOf("p1.jpg", "p2.pdf"), vm.ui.value.attachments.map { it.name })
        assertEquals(listOf(failure), vm.ui.value.rejectedAttachments)
        assertEquals(1, vm.ui.value.overLimit)

        // A new share to the same conversation arrives while these two files are being imported: neither of the two copies being imported is deleted early.
        assertTrue(vm.send("New multiple pictures", ok))
        assertTrue(vm.ui.value.importing)
        val n1 = SharedDraftAttachment("n1.jpg", "n1.jpg", 1, photo = true)
        assertTrue(vm.openSharedDraft(SharedDraft("", "Overwrite", listOf(n1)), inCurrentConversation = true))
        assertTrue(drafts.attachmentFile("p1.jpg")!!.exists())
        assertTrue(drafts.attachmentFile("p2.pdf")!!.exists())

        releaseImport.complete(Unit)
        runCurrent()
        assertTrue(bothExisted)
        assertFalse(drafts.attachmentFile("p1.jpg")!!.exists())
        assertFalse(drafts.attachmentFile("p2.pdf")!!.exists())
        assertTrue(drafts.attachmentFile("n1.jpg")!!.exists())
    }

    @Test fun startWaitsUntilServiceFinishedPreviousTask() = runTest {
        val busy = MutableStateFlow(true)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), busy)
        runCurrent()
        assertTrue(vm.send("Next one", ok))
        runCurrent()
        assertTrue(calls.isEmpty())
        busy.value = false
        runCurrent()
        assertEquals(listOf("start:Next one"), calls)
    }

    @Test fun stopWhileQueuedBehindServiceCancelsTheStart() = runTest {
        val busy = MutableStateFlow(true)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), busy)
        runCurrent()
        assertTrue(vm.send("Next one", ok))
        runCurrent()
        vm.cancel()
        busy.value = false
        runCurrent()
        assertTrue(calls.toString(), calls.isEmpty()) // Not started, and the previous task still wrapping up in the service is not cancelled either
        assertEquals(ExchangeStatus.Cancelled(), vm.ui.value.exchanges.single().status)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertFalse(vm.ui.value.pip.visible)
    }

    // While waiting for the service to be free, the message says it is waiting for the previous task so it does not look stuck; once handed to the service it switches to the task's own progress
    @Test fun waitingMessageSaysItWaitsForThePreviousTask() = runTest {
        val busy = MutableStateFlow(true)
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), busy)
        runCurrent()
        assertTrue(vm.send("Next one", ok))
        runCurrent()
        val waiting = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Working, waiting.status)
        assertEquals("Starts after the previous task finishes", ChatCopy.progressLine(waiting))
        busy.value = false
        runCurrent()
        assertEquals(listOf("start:Next one"), calls)
        emit(TaskState.Running(1, "Opening Settings", reason = "Opening Settings"))
        assertEquals("Opening Settings", ChatCopy.progressLine(vm.ui.value.exchanges.single()))
    }

    // The chat page sees the service is free and hands over, but before that something elsewhere (schedule, computer) started one first: the service queues this one behind it (not lost),
    // the conversation shows it is queued; after that task finishes this one starts as usual and completes
    private fun TestScope.raceVm(): ChatViewModel {
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), MutableStateFlow(false),
            shownTask = shown, activeConversations = active).also { runCurrent() }
        assertTrue(vm.send("Book a meeting room", ok))
        assertEquals(listOf("start:Book a meeting room"), calls)
        val mine = vm.ui.value.conversationId!!
        // A task elsewhere started first and is shown in the service: it is not attached to this conversation
        active.value = listOf("remote")
        shown.value = "remote" to TaskState.Running(3, "Track the parcel")
        emit(TaskState.Running(3, "Track the parcel"))
        assertEquals("Book a meeting room", vm.ui.value.exchanges.single().goal)
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)
        // This one is queued behind it, and the service shows its queued state
        val queued = TaskState.Held(GateReason.queued("Queued: 1 task ahead"))
        active.value = listOf("remote", mine)
        shown.value = mine to queued
        emit(queued)
        return vm
    }

    @Test fun messageQueuedBehindATaskStartedElsewhereStartsAfterIt() = runTest {
        val vm = raceVm()
        val mine = vm.ui.value.conversationId!!
        assertEquals(ExchangeStatus.Queued("Queued: 1 task ahead"), vm.ui.value.exchanges.single().status)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
        // That task finishes, this one is released and runs until done
        active.value = listOf(mine)
        shown.value = mine to TaskState.Running(1, "Opening Calendar", reason = "Opening Calendar")
        emit(TaskState.Running(1, "Opening Calendar", reason = "Opening Calendar"))
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)
        shown.value = mine to TaskState.Succeeded("Booked")
        emit(TaskState.Succeeded("Booked"))
        assertEquals("Booked", (vm.ui.value.exchanges.single().status as ExchangeStatus.Done).answer)
    }

    // Tapping stop while queued: stops only this conversation's one, and does not send a stop without a number (that would stop the task the service is showing, started elsewhere)
    @Test fun stopWhileQueuedInServiceCancelsOnlyThisMessage() = runTest {
        val vm = raceVm()
        val mine = vm.ui.value.conversationId!!
        vm.cancel()
        assertEquals("cancel@$mine", calls.last())
        assertFalse("cancel" in calls)
    }

    @Test fun historyLoadsWhenOpeningConversation() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("Check the weather", "Sunny\nEvidence:Weather app", "succeeded"))
        store.append(id, Turn("Book a ticket", "Could not get past the captcha", "failed"))
        store.append(id, Turn("Check the balance", "Balance is 10 dollars\nEvidence:Wallet page", "unverified", note = "Screenshot blocked"))
        val vm = vm(store)
        vm.openConversation(id)
        val ex = vm.ui.value.exchanges
        assertEquals(listOf("Check the weather", "Book a ticket", "Check the balance"), ex.map { it.goal })
        assertEquals(ExchangeStatus.Done("Balance is 10 dollars", "Wallet page", verified = false, note = "Screenshot blocked"), ex[2].status)
        assertEquals(ExchangeStatus.Done("Sunny", "Weather app"), ex[0].status)
        assertEquals(ExchangeStatus.Failed("Could not get past the captcha"), ex[1].status)

        vm.send("Check once more", ok)
        assertEquals("start:Check once more", calls.last())
        assertEquals(id, vm.ui.value.conversationId)
    }

    @Test fun confirmationCardShowsButtons() = runTest {
        val vm = vm()
        assertTrue(vm.send("Tell Alex see you tomorrow", ok))
        emit(TaskState.Running(3, "Typing", "phone_type_text"))
        did(3, "act", "phone_type_text", "com.chat", "changed")
        val waiting = TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.send, "Alex", "See you tomorrow", null, "com.chat"))
        emit(waiting)
        val ex = vm.ui.value.exchanges.last()
        assertEquals(ExchangeStatus.NeedsConfirmation("Needs your OK: Send", "In Chat\nTo: Alex\nContent: See you tomorrow", ConfirmationNotifier.requestKey(waiting)), ex.status)
        assertEquals(StepState.Wait, ex.steps.last().state)
        assertEquals(PipMode.NeedsYou, vm.ui.value.pip.mode)
        assertEquals("Waiting for your OK", liveLine(ex))
        assertFalse(vm.ui.value.operatingPhone)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
        // After answering, back to running
        emit(TaskState.Running(4, "", null))
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)
    }

    @Test fun approveCallsAction() = runTest {
        val vm = vm()
        // The card button carries the declaration it belongs to
        vm.approve(7)
        vm.decline(8)
        assertEquals(listOf("approve:7", "decline:8"), calls)
    }

    @Test fun endedTaskCarriesItsRunId() = runTest {
        val endedRunId = MutableStateFlow<String?>("r-before")
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("Check the weather", "Sunny", "succeeded", runId = "r-old"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, endedRunId = endedRunId)
        runCurrent()
        vm.openConversation(id)
        assertEquals("r-old", vm.ui.value.exchanges.single().runId)

        vm.send("Check the battery", ok)
        emit(TaskState.Running(1, "Looking", "phone_observe"))
        assertNull(vm.ui.value.exchanges.last().runId) // No entry while still running
        // The service records this run's number first and then reports the end
        endedRunId.value = "r-new"
        emit(TaskState.Succeeded("85%"))
        assertEquals("r-new", vm.ui.value.exchanges.last().runId)

        // The next task's number arrives later: the one that already ended does not change with it
        vm.send("Check again", ok)
        emit(TaskState.Running(1, "Looking", "phone_observe"))
        endedRunId.value = "r-next"
        runCurrent()
        assertEquals("r-new", vm.ui.value.exchanges[1].runId)
        emit(TaskState.Failed("Not found", FailKind.GaveUp))
        assertEquals("r-next", vm.ui.value.exchanges[2].runId)
        assertEquals("r-new", vm.ui.value.exchanges[1].runId)
    }

    // Stop: stopped on the spot and the input box is freed; when the handover is still being written it is marked "Organizing", and once written into the conversation it becomes this turn's answer
    @Test fun stoppedTurnShowsSummaryWhenItArrives() = runTest {
        val endedRunId = MutableStateFlow<String?>(null)
        val summarizing = MutableStateFlow<Set<String>>(emptySet())
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, endedRunId = endedRunId, summarizing = summarizing)
        runCurrent()
        vm.openConversation(id)
        vm.send("Look at four Settings pages", ok)
        emit(TaskState.Running(1, "Looking", "phone_launch_app"))
        vm.cancel()
        assertEquals("cancel", calls.last())
        // The service registers "Organizing" first and records the number, then reports the end, then records the "Cancelled" turn
        summarizing.value = setOf("r1")
        endedRunId.value = "r1"
        emit(TaskState.Cancelled)
        store.append(id, Turn("Look at four Settings pages", "Cancelled", "cancelled", runId = "r1"))
        runCurrent()
        assertEquals(ExchangeStatus.Cancelled(summarizing = true), vm.ui.value.exchanges.single().status)
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)

        store.updateTurn(id, "r1") { it.copy(outcome = "Finished viewing Network and Bluetooth before stopping; Display and Sound not yet viewed.") }
        runCurrent()
        summarizing.value = emptySet()
        runCurrent()
        val ex = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Cancelled("Finished viewing Network and Bluetooth before stopping; Display and Sound not yet viewed."), ex.status)
        assertEquals("r1", ex.runId)
        // Reopening the conversation: the handover is read from the saved copy
        vm.newConversation()
        vm.openConversation(id)
        assertEquals(ExchangeStatus.Cancelled("Finished viewing Network and Bluetooth before stopping; Display and Sound not yet viewed."), vm.ui.value.exchanges.single().status)
    }

    // The handover cannot be written (or there is nothing to hand over): "Organizing" is removed and only "Stopped" is left
    @Test fun stoppedTurnWithoutSummaryDropsTheHint() = runTest {
        val endedRunId = MutableStateFlow<String?>(null)
        val summarizing = MutableStateFlow<Set<String>>(emptySet())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), endedRunId = endedRunId, summarizing = summarizing)
        runCurrent()
        vm.send("Check Settings", ok)
        emit(TaskState.Running(1, "Looking", "phone_launch_app"))
        summarizing.value = setOf("r2")
        endedRunId.value = "r2"
        emit(TaskState.Cancelled)
        assertEquals(ExchangeStatus.Cancelled(summarizing = true), vm.ui.value.exchanges.single().status)
        summarizing.value = emptySet()
        runCurrent()
        assertEquals(ExchangeStatus.Cancelled(), vm.ui.value.exchanges.single().status)
    }

    @Test fun conversationSwitchesKeepOwnAttachmentsAndCapability() = runTest {
        for (parallel in listOf(false, true)) {
            val store = ConversationStore(tmp.newFolder())
            store.append("a", Turn("First thing", "Done", "succeeded"))
            store.append("b", Turn("Second thing", "Done", "succeeded"))
            val vm = ChatViewModel(
                backgroundScope, state, stage, actions, store,
                sandboxReady = MutableStateFlow(true),
                parallelFlag = { parallel }, shownTask = shown, activeConversations = active,
            ).also { runCurrent() }
            vm.openConversation("a")
            vm.attach(listOf("content://draft/$parallel"))
            runCurrent()
            val pending = vm.ui.value.attachments
            assertEquals("parallel=$parallel", listOf("content://draft/$parallel"), pending.map { it.uri })

            vm.openConversation("b")
            assertTrue("parallel=$parallel", vm.ui.value.attachEnabled)
            assertTrue("parallel=$parallel", vm.ui.value.attachments.isEmpty())
            vm.openConversation("a")
            assertTrue("parallel=$parallel", vm.ui.value.attachEnabled)
            assertEquals("parallel=$parallel", pending, vm.ui.value.attachments)

            // A new conversation has its own empty input box; device capability and the original conversation's pending attachments must not be lost.
            vm.newConversation()
            assertTrue("parallel=$parallel", vm.ui.value.attachEnabled)
            assertTrue("parallel=$parallel", vm.ui.value.attachments.isEmpty())
            vm.openConversation("a")
            assertTrue("parallel=$parallel", vm.ui.value.attachEnabled)
            assertEquals("parallel=$parallel", pending, vm.ui.value.attachments)
        }
    }

    @Test fun partialAttachmentFailureKeepsDraftUntilFailedFileIsRemoved() = runTest {
        val sandbox = MutableStateFlow(false)
        val imported = mutableListOf<Pair<String, List<String>>>()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = sandbox,
            importAttachments = { id, uris ->
                imported += id to uris
                ImportResult(
                    listOf("/workspace/inbox/report (1).csv" to 2048L),
                    if (uris.size > 1) listOf("big.iso") else emptyList(),
                    if (uris.size > 1) listOf(com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure("big.iso", com.ganguydhrubo.aira.cap.sandbox.AttachmentFailureReason.TOO_LARGE)) else emptyList(),
                )
            },
            describeAttachments = { uris -> uris.map { PendingAttachment(it, if (it.endsWith("1")) "report.csv" else "big.iso", 10L) } },
        ).also { runCurrent() }
        // Sandbox not ready: no attachment button, and none is accepted
        assertFalse(vm.ui.value.attachEnabled)
        vm.attach(listOf("content://x/1"))
        runCurrent()
        assertTrue(vm.ui.value.attachments.isEmpty())

        sandbox.value = true
        runCurrent()
        assertTrue(vm.ui.value.attachEnabled)
        // When chosen it is only attached above the input box, not copied
        vm.attach(listOf("content://x/1", "content://x/2"))
        runCurrent()
        assertEquals(listOf("content://x/1", "content://x/2"), vm.ui.value.attachments.map { it.uri })
        assertTrue(imported.isEmpty())

        // On partial failure it does not start; the text and the whole batch of attachments are kept for the user to choose how to continue.
        vm.input("Summarize this")
        assertTrue(vm.send(vm.ui.value.input, ok))
        runCurrent()
        val id = vm.ui.value.conversationId!!
        assertEquals(listOf(id to listOf("content://x/1", "content://x/2")), imported)
        assertTrue(calls.isEmpty())
        assertEquals("Summarize this", vm.ui.value.input)
        assertEquals(listOf("content://x/1", "content://x/2"), vm.ui.value.attachments.map { it.uri })
        assertEquals(listOf("big.iso"), vm.ui.value.rejectedAttachments.map { it.name })
        assertEquals(com.ganguydhrubo.aira.cap.sandbox.AttachmentFailureReason.TOO_LARGE, vm.ui.value.rejectedAttachments.single().reason)
        assertFalse(vm.ui.value.importing)

        // After the user explicitly removes the failed items, send the remaining attachments.
        vm.removeAttachment("content://x/2")
        assertTrue(vm.send(vm.ui.value.input, ok))
        runCurrent()
        assertEquals(id to listOf("content://x/1"), imported.last())
        assertEquals(listOf("start:Summarize this\n" + AttachmentLines.line("/workspace/inbox/report (1).csv", "2 KB")), calls)
        assertTrue(vm.ui.value.attachments.isEmpty())
        assertTrue(vm.ui.value.input.isEmpty())
        // While this conversation is running a task itself it does not accept attachments (attachments start only with a new task directly)
        emit(TaskState.Running(1, "Working"))
        vm.attach(listOf("content://x/3"))
        runCurrent()
        assertTrue(vm.ui.value.attachments.isEmpty())
    }

    @Test fun attachmentsAloneCanBeSent() = runTest {
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true),
            importAttachments = { _, _ -> com.ganguydhrubo.aira.cap.sandbox.ImportResult(listOf("/workspace/inbox/a.jpg" to 3L * 1024 * 1024), emptyList()) },
        ).also { runCurrent() }
        assertTrue(vm.toggleAttachment(PendingAttachment("content://m/1", "a.jpg", 1L)))
        assertTrue(vm.send("", ok))
        runCurrent()
        assertEquals(listOf("start:" + AttachmentLines.line("/workspace/inbox/a.jpg", "3.0 MB")), calls)
    }

    @Test fun failedImportWithTextKeepsDraftAndCanBeRetried() = runTest {
        var fails = true
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true),
            importAttachments = { _, _ ->
                if (fails) throw java.io.IOException("read failed")
                ImportResult(listOf("/workspace/inbox/a.pdf" to 1L), emptyList())
            },
        ).also { runCurrent() }
        vm.input("Analyze this file")
        vm.toggleAttachment(PendingAttachment("content://a", "a.pdf", 1L))
        assertTrue(vm.send(vm.ui.value.input, ok))
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals("Analyze this file", vm.ui.value.input)
        assertEquals(listOf("a.pdf"), vm.ui.value.attachments.map { it.name })
        assertEquals(listOf("a.pdf"), vm.ui.value.rejectedAttachments.map { it.name })
        fails = false
        assertTrue(vm.send(vm.ui.value.input, ok))
        runCurrent()
        assertEquals(listOf("start:Analyze this file\n" + AttachmentLines.line("/workspace/inbox/a.pdf", "1 B")), calls)
        assertTrue(vm.ui.value.attachments.isEmpty())
    }

    @Test fun nothingIsSentWhenEveryAttachmentFailsAndThereAreNoWords() = runTest {
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true),
            importAttachments = { _, _ -> com.ganguydhrubo.aira.cap.sandbox.ImportResult(emptyList(), listOf("huge.mov")) },
        ).also { runCurrent() }
        vm.toggleAttachment(PendingAttachment("content://m/1", "huge.mov", 1L))
        vm.send("", ok)
        runCurrent()
        assertTrue(calls.isEmpty())
        assertTrue(vm.ui.value.exchanges.isEmpty())
        assertEquals(listOf("huge.mov"), vm.ui.value.rejectedAttachments.map { it.name })
    }

    @Test fun pickingPhotosStopsAtTheLimit() = runTest {
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            sandboxReady = MutableStateFlow(true),
            describeAttachments = { uris -> uris.map { PendingAttachment(it, "p.jpg", 1L) } },
        ).also { runCurrent() }
        repeat(AttachTray.LIMIT) { assertTrue(vm.toggleAttachment(PendingAttachment("content://m/$it", "p.jpg", 1L))) }
        assertFalse(vm.toggleAttachment(PendingAttachment("content://m/x", "p.jpg", 1L)))
        // Tapping the already chosen one again cancels it
        assertTrue(vm.toggleAttachment(PendingAttachment("content://m/0", "p.jpg", 1L)))
        assertEquals(AttachTray.LIMIT - 1, vm.ui.value.attachments.size)
        vm.attach(listOf("content://f/1", "content://f/2"))
        runCurrent()
        assertEquals(AttachTray.LIMIT, vm.ui.value.attachments.size)
        assertEquals(1, vm.ui.value.overLimit)
        vm.dismissRejected()
        assertEquals(0, vm.ui.value.overLimit)
    }

    @Test fun sharedFilesShowOnTheLiveExchangeAndAreRestored() = runTest {
        val files = MutableStateFlow<List<com.ganguydhrubo.aira.chat.SharedFile>>(emptyList())
        val store = ConversationStore(tmp.newFolder())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, sharedFiles = files).also { runCurrent() }
        vm.send("Export the table", ok)
        emit(TaskState.Running(1, "Organizing"))
        val f = com.ganguydhrubo.aira.chat.SharedFile("table.xlsx", 5000, "Download/Aira/table.xlsx", "content://media/1")
        files.value = listOf(f)
        runCurrent()
        assertEquals(listOf(f), vm.ui.value.exchanges.last().files)
        emit(TaskState.Succeeded("Done\nEvidence: Exported"))
        assertEquals(listOf(f), vm.ui.value.exchanges.last().files)

        val id = vm.ui.value.conversationId!!
        store.append(id, Turn("Export the table", "Done", "succeeded"), listOf(f))
        vm.openConversation(id)
        assertEquals(listOf(f), vm.ui.value.exchanges.single().files)
    }

    @Test fun sizeLabels() {
        assertEquals("12 B", ChatViewModel.sizeLabel(12))
        assertEquals("2 KB", ChatViewModel.sizeLabel(2048))
        assertEquals("1.5 MB", ChatViewModel.sizeLabel(1_572_864))
    }

    // ---- Parallel tasks (switch parallelTasks is on) ----
    private val shown = MutableStateFlow<Pair<String, TaskState>?>(null)
    private val active = MutableStateFlow<List<String>>(emptyList())

    private fun TestScope.parallelVm(
        store: ConversationStore,
        files: MutableStateFlow<List<com.ganguydhrubo.aira.chat.SharedFile>> = MutableStateFlow(emptyList()),
        sandbox: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ) = ChatViewModel(
        backgroundScope, state, stage, actions, store, serviceBusy = MutableStateFlow(true),
        parallelFlag = { true }, shownTask = shown, activeConversations = active, runGoal = { if (it == "b") "Track the parcel" else null },
        sharedFiles = files, sandboxReady = sandbox,
    ).also { runCurrent() }

    private fun TestScope.show(conversationId: String, s: TaskState) {
        shown.value = conversationId to s
        runCurrent()
    }

    /** Delete the conversation on screen: replaced on the spot by a new empty conversation, the drawer no longer lists it, and the deletion is left to the background. */
    @Test fun deletingTheOpenConversationShowsAFreshOne() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        store.append("b", Turn("Book a ticket", "Done", "succeeded"))
        val removed = mutableListOf<String>()
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, removeConversation = { removed += it; store.delete(it) }).also { runCurrent() }
        vm.openConversation("a")
        assertEquals(1, vm.ui.value.exchanges.size)

        vm.deleteConversation("a")
        runCurrent()
        assertEquals(listOf("a"), removed)
        assertEquals(setOf("a"), vm.deleted.value)
        assertNull(vm.ui.value.conversationId)
        assertTrue(vm.ui.value.exchanges.isEmpty())
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)

        // Deleting another conversation: the one on screen is untouched
        vm.openConversation("b")
        vm.deleteConversation("x")
        runCurrent()
        assertEquals("b", vm.ui.value.conversationId)
        assertEquals(listOf("Book a ticket"), vm.ui.value.exchanges.map { it.goal })
    }

    /** Bulk delete: several deleted together, progress moves forward one by one; one that cannot be deleted does not block the rest, and the end honestly says how many failed. */
    @Test fun deletingABatchReportsProgressAndFailures() = runTest {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        listOf("a", "b", "c").forEach { store.append(it, Turn("Question $it", "OK", "succeeded")) }
        val blocker = java.io.File(dir, "b.json.tmp")
        assertTrue(blocker.mkdir())
        val removed = mutableListOf<String>()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, store,
            removeConversation = { id ->
                store.delete(id)
                removed += id
            },
        ).also { runCurrent() }

        vm.deleteConversations(listOf("a", "b", "c"))
        // After submitting it is taken out of the drawer on the spot, without waiting for the background delete to finish
        assertEquals(setOf("a", "b", "c"), vm.deleted.value)
        assertEquals(DeleteBatch(3, 0, 0), vm.deleteBatch.value)

        runCurrent()
        assertEquals(listOf("a", "c"), removed)
        assertEquals(setOf("a", "c"), vm.deleted.value)
        assertEquals(listOf("b"), store.list().map { it.id })
        assertEquals(DeleteBatch(3, 3, 1), vm.deleteBatch.value)
        assertTrue(vm.deleteBatch.value!!.finished)

        assertTrue(blocker.delete())
        vm.deleteConversations(listOf("b"))
        runCurrent()
        assertEquals(listOf("a", "c", "b"), removed)
        assertTrue(store.list().isEmpty())
        assertEquals(DeleteBatch(1, 1, 0), vm.deleteBatch.value)
        vm.clearDeleteBatch()
        assertNull(vm.deleteBatch.value)
    }

    /** Rename and pin in the drawer: saved, and the drawer reorders by what is saved (pinned ones in the "Pinned" section, most recently pinned first); deleted conversations are no longer changed. */
    @Test fun renameAndPinReorderTheDrawer() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        store.append("b", Turn("Book a ticket", "Done", "succeeded"))
        store.append("c", Turn("Write the weekly report", "Done", "succeeded"))
        var now = 1_000L
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, clock = { now }, removeConversation = { store.delete(it) }).also { runCurrent() }
        fun sections() = drawerSections(store.list(), CurrentConversation(null, false, "", ""), emptyList(), vm::runningGoal, vm.canSwitch(), 0L)

        vm.renameConversation("b", " Ticket home ")
        vm.setPinned("c", true)
        now = 2_000L
        vm.setPinned("b", true)
        val s = sections()
        assertEquals(listOf("Ticket home", "Write the weekly report"), s.pinned.map { it.title })
        assertEquals(listOf("a"), s.recent.map { it.id })

        vm.setPinned("b", false)
        assertEquals(listOf("c"), sections().pinned.map { it.id })
        assertEquals(setOf("a", "b"), sections().recent.mapNotNull { it.id }.toSet())

        vm.deleteConversation("c")
        runCurrent()
        vm.renameConversation("c", "Should not be written")
        vm.setPinned("c", true)
        assertNull(store.title("c"))
        assertNull(store.pinnedAt("c"))
    }

    /** A deleted conversation had something saved into it again (the floating capsule continues talking in that number): the drawer lists it again. */
    @Test fun aDeletedConversationThatIsWrittenAgainIsListedAgain() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, removeConversation = { store.delete(it) }).also { runCurrent() }
        vm.deleteConversation("a")
        runCurrent()
        assertEquals(setOf("a"), vm.deleted.value)
        store.append("a", Turn("Once more", "OK", "succeeded"))
        runCurrent()
        assertTrue(vm.deleted.value.isEmpty())
    }

    /** In parallel mode, deleting the on-screen conversation whose task is running: it no longer follows that task, and the task's later states are not attached to the new conversation. */
    @Test fun deletingARunningOpenConversationStopsFollowingIt() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = parallelVm(store)
        vm.switchTo("a")
        assertTrue(vm.send("Settings version number", ok))
        active.value = listOf("a")
        show("a", TaskState.Running(1, "Opening Settings"))
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)

        vm.deleteConversation("a")
        runCurrent()
        val fresh = vm.ui.value.conversationId
        assertTrue(fresh != null && fresh != "a")
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertFalse(vm.ui.value.pip.visible)
        show("a", TaskState.Running(2, "Viewing the screen"))
        show("a", TaskState.Cancelled)
        assertTrue(vm.ui.value.exchanges.isEmpty())
        assertEquals(fresh, vm.ui.value.conversationId)
    }

    @Test fun otherRunningExcludesCurrent() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        vm.switchTo("a")
        active.value = listOf("a", "b", "c")
        runCurrent()
        assertEquals(listOf("b", "c"), vm.otherRunning.value)
        vm.switchTo("b")
        runCurrent()
        assertEquals(listOf("a", "c"), vm.otherRunning.value)
    }

    @Test fun switchToLoadsThatConversation() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("b", Turn("Check the weather", "Sunny\nEvidence:Weather app", "succeeded"))
        val vm = parallelVm(store)
        // The task of conversation a is running
        vm.switchTo("a")
        assertTrue(vm.send("Settings version number", ok))
        show("a", TaskState.Running(1, "Opening Settings"))
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)

        // Conversation b also has a task running: switch over, the service shows it first, history is loaded and its current state is picked up
        active.value = listOf("a", "b")
        show("b", TaskState.Running(2, "Viewing the screen"))
        vm.switchTo("b")
        assertEquals("b", vm.ui.value.conversationId)
        assertTrue("show:b" in calls)
        assertEquals(listOf("Check the weather", "Track the parcel"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)
        // a's state does not enter b's conversation
        show("a", TaskState.Succeeded("done"))
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)

        // The screen shows b: stop is sent only to b's task, without changing the display first
        calls.clear()
        vm.cancel()
        assertEquals(listOf("cancel@b"), calls)

        // A new conversation with no task: a new task can start even while other tasks are still running, without waiting for the service to be free
        vm.newConversation()
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        assertTrue(vm.send("Create an alarm", ok))
        assertEquals("start:Create an alarm", calls.last())
    }

    /** In parallel mode switching conversation rebuilds the whole ChatUi: device attachment support is a capability and does not change with the conversation, so one switch must not make the plus button vanish. */
    @Test fun switchToKeepsAttachmentsEnabled() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("b", Turn("Check the weather", "Sunny", "succeeded"))
        val vm = parallelVm(store, sandbox = MutableStateFlow(true))
        assertTrue(vm.ui.value.attachEnabled)

        // Switching back and forth between idle conversations
        vm.switchTo("a")
        assertTrue(vm.ui.value.attachEnabled)
        vm.switchTo("b")
        assertTrue(vm.ui.value.attachEnabled)

        // Switching to another conversation while one conversation's task is running
        vm.switchTo("a")
        assertTrue(vm.send("Settings version number", ok))
        show("a", TaskState.Running(1, "Opening Settings"))
        vm.switchTo("b")
        assertTrue(vm.ui.value.attachEnabled)
    }

    private val learnCalls = mutableListOf<String>()
    private val savedNotes = mutableListOf<com.ganguydhrubo.aira.memory.RunNotes>()
    private val learning = object : LearningActions {
        override suspend fun undo(token: String): Boolean { learnCalls += "undo:$token"; return token != "expired" }
        override suspend fun approve(pendingId: String): Boolean { learnCalls += "approve:$pendingId"; return true }
        override suspend fun forget(memoryId: String): Boolean { learnCalls += "forget:$memoryId"; return true }
        override fun viewSkill(draftId: String) { learnCalls += "view:$draftId" }
        override suspend fun restoreSkill(name: String) { learnCalls += "restore:$name" }
        override suspend fun deleteSkill(name: String) { learnCalls += "delete:$name" }
        override suspend fun save(notes: com.ganguydhrubo.aira.memory.RunNotes) { savedNotes += notes }
    }
    private val notesFlow = MutableStateFlow<Map<String, com.ganguydhrubo.aira.memory.RunNotes>>(emptyMap())
    private fun item(id: String, content: String) = com.ganguydhrubo.aira.core.learn.memory.MemoryItem(
        id, com.ganguydhrubo.aira.core.learn.memory.MemoryKind.preference, content, emptyList(),
        com.ganguydhrubo.aira.core.learn.memory.MemorySource("manual", atMs = 0), com.ganguydhrubo.aira.core.learn.memory.MemoryStatus.active, createdAt = 0, updatedAt = 0,
    )
    private val items = MutableStateFlow(listOf(item("a", "The user orders takeout without coriander"), item("b", "The user drinks coffee without sugar"), item("p1", "Compare prices before ordering takeout")))

    private fun TestScope.vmWithHistory(): ChatViewModel {
        val store = ConversationStore(tmp.newFolder())
        store.append("c1", Turn("Order takeout", "Order placed\nEvidence: Order page", "succeeded", runId = "r1"))
        return ChatViewModel(backgroundScope, state, stage, actions, store, runNotes = notesFlow, learning = learning, memoryItems = items).also {
            runCurrent(); it.openConversation("c1"); runCurrent()
        }
    }

    private val remembered = com.ganguydhrubo.aira.core.learn.memory.MemoryNote(com.ganguydhrubo.aira.core.learn.memory.NoteKind.added, "a", "t1", null)
    private val procedure = com.ganguydhrubo.aira.core.learn.memory.MemoryNote(com.ganguydhrubo.aira.core.learn.memory.NoteKind.pending, "p1", "t2", "p1")

    @Test fun memoryNotesShownUnderResult() = runTest {
        val vm = vmWithHistory()
        notesFlow.value = mapOf("r1" to com.ganguydhrubo.aira.memory.RunNotes("c1", "r1", listOf(remembered)))
        runCurrent()
        val note = vm.ui.value.exchanges.single().memoryNotes.single()
        assertEquals("Remembered: The user orders takeout without coriander", vm.noteText(note))
        // Content is fetched live: after that one is deleted it reads "A deleted memory"
        items.value = items.value.filter { it.id != "a" }
        assertEquals("Remembered: A deleted memory", vm.noteText(note))
        // On reopening the conversation it is read back from the saved turn (only the kind and the number are saved)
        val store = ConversationStore(tmp.newFolder())
        store.append("c2", Turn("Order takeout", "ok", "succeeded", runId = "r2", memoryNotes = listOf(remembered), usedMemory = listOf("a")))
        val vm2 = ChatViewModel(backgroundScope, state, stage, actions, store).also { runCurrent(); it.openConversation("c2"); runCurrent() }
        assertEquals(listOf(remembered), vm2.ui.value.exchanges.single().memoryNotes)
    }

    @Test fun undoRemovesNote() = runTest {
        val vm = vmWithHistory()
        val expired = remembered.copy(undoToken = "expired")
        notesFlow.value = mapOf("r1" to com.ganguydhrubo.aira.memory.RunNotes("c1", "r1", listOf(remembered, expired)))
        runCurrent()
        vm.undoNote("r1", remembered); runCurrent()
        assertEquals(listOf("undo:t1"), learnCalls)
        assertEquals(listOf(expired), vm.ui.value.exchanges.single().memoryNotes)
        // Token expired: the notice is not deleted, only the "Undo" is removed
        vm.undoNote("r1", expired); runCurrent()
        assertEquals(listOf(expired.copy(undoToken = null)), vm.ui.value.exchanges.single().memoryNotes)
        assertEquals(listOf(expired.copy(undoToken = null)), savedNotes.last().memoryNotes)
    }

    @Test fun pendingProcedureShowsYesNo() = runTest {
        val vm = vmWithHistory()
        val second = procedure.copy(undoToken = "expired", pendingId = "p2", memoryId = "p2")
        notesFlow.value = mapOf("r1" to com.ganguydhrubo.aira.memory.RunNotes("c1", "r1", listOf(procedure, second)))
        runCurrent()
        assertEquals("Should I do this from now on? Compare prices before ordering takeout", vm.noteText(procedure))
        vm.approveNote("r1", procedure); runCurrent()
        assertEquals(listOf("approve:p1"), learnCalls)
        // At "No" the token is already invalid: the procedure is deleted directly
        vm.rejectNote("r1", vm.ui.value.exchanges.single().memoryNotes.single()); runCurrent()
        assertEquals(listOf("approve:p1", "undo:expired", "forget:p2"), learnCalls)
        assertTrue(vm.ui.value.exchanges.single().memoryNotes.isEmpty())
    }

    @Test fun usedMemoryCountShown() = runTest {
        val vm = vmWithHistory()
        notesFlow.value = mapOf("r1" to com.ganguydhrubo.aira.memory.RunNotes("c1", "r1", usedMemory = listOf("a", "b")))
        runCurrent()
        val ex = vm.ui.value.exchanges.single()
        assertEquals(listOf("The user orders takeout without coriander", "The user drinks coffee without sugar"), vm.usedMemoryTexts(ex.usedMemory))
        // After everything is cleared it is no longer listed (the interface uses this to hide "Used n memories")
        items.value = emptyList()
        assertTrue(vm.usedMemoryTexts(ex.usedMemory).isEmpty())
    }

    @Test fun suspendedSkillRestoreAndView() = runTest {
        val vm = vmWithHistory()
        val learned = com.ganguydhrubo.aira.core.learn.skills.SkillNote("Aira learned a skill: sending a message", draftId = "d1")
        val suspended = com.ganguydhrubo.aira.core.learn.skills.SkillNote("This skill has not worked well lately, so it was turned off", suspended = "chat-msg")
        notesFlow.value = mapOf("r1" to com.ganguydhrubo.aira.memory.RunNotes("c1", "r1", skillNotes = listOf(learned, suspended)))
        runCurrent()
        vm.viewSkill(learned)
        vm.restoreSkill("r1", suspended); runCurrent()
        assertEquals(listOf("view:d1", "restore:chat-msg"), learnCalls)
        assertEquals(listOf(learned), vm.ui.value.exchanges.single().skillNotes)
    }

    // Pressing a button in a conversation with no task never lands on another conversation's task; what is carried is the conversation on screen at that moment
    @Test fun buttonsInConversationWithoutRunGoNowhere() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        active.value = listOf("a")
        show("a", TaskState.WaitingInput("Which one?", null))
        vm.switchTo("b")
        calls.clear()
        vm.cancel(); vm.resume(); vm.answer("The first one"); vm.approve(7)
        assertTrue(calls.isEmpty())

        vm.switchTo("a")
        calls.clear()
        vm.resume()
        vm.switchTo("b")
        assertEquals(listOf("resume@a"), calls.filter { "@" in it })
    }

    // Takeover progress follows only the task of the conversation on screen; it is cleared when switching to a conversation with no task
    @Test fun takeoverStageFollowsScreenConversation() = runTest {
        val vm = parallelVm(ConversationStore(tmp.newFolder()))
        active.value = listOf("a")
        vm.switchTo("a")
        show("a", TaskState.WaitingTakeover("login", "Please log in"))
        stage.value = Takeover.Stage.HandedOver
        runCurrent()
        assertEquals(Takeover.Stage.HandedOver, vm.ui.value.takeoverStage)
        vm.switchTo("b")
        assertEquals(Takeover.Stage.None, vm.ui.value.takeoverStage)
        stage.value = Takeover.Stage.Waiting
        runCurrent()
        assertEquals(Takeover.Stage.None, vm.ui.value.takeoverStage)
        vm.newConversation()
        assertEquals(Takeover.Stage.None, vm.ui.value.takeoverStage)
    }

    // Exported files, like the success criteria, belong to each task: when the service is showing another conversation's task, they are not attached to the card of the on-screen conversation
    @Test fun sharedFilesFollowScreenConversation() = runTest {
        val files = MutableStateFlow<List<com.ganguydhrubo.aira.chat.SharedFile>>(emptyList())
        val vm = parallelVm(ConversationStore(tmp.newFolder()), files)
        active.value = listOf("a", "b")
        vm.switchTo("a")
        show("a", TaskState.Running(1, "Organizing"))
        val mine = com.ganguydhrubo.aira.chat.SharedFile("a.csv", 1, "Download/Aira/a.csv", "content://media/1")
        files.value = listOf(mine)
        runCurrent()
        assertEquals(listOf(mine), vm.ui.value.exchanges.last().files)
        show("b", TaskState.Running(1, "Track the parcel"))
        files.value = listOf(com.ganguydhrubo.aira.chat.SharedFile("b.csv", 1, "Download/Aira/b.csv", "content://media/2"))
        runCurrent()
        assertEquals(listOf(mine), vm.ui.value.exchanges.last().files)
    }

    // Each conversation's card uses the run number of its own run, regardless of which task the service is showing at the time
    @Test fun endedCardUsesItsConversationsRunId() = runTest {
        val ended = MutableStateFlow<Map<String, String?>>(emptyMap())
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), serviceBusy = MutableStateFlow(true),
            endedRunId = MutableStateFlow("r-shown-other"), endedRunIds = ended,
            parallelFlag = { true }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        vm.switchTo("a")
        assertTrue(vm.send("Settings version number", ok))
        show("a", TaskState.Running(1, "Opening Settings"))
        // The other conversation's task ended, and it is recorded only under its own name
        ended.value = mapOf("b" to "r-b")
        runCurrent()
        assertNull(vm.ui.value.exchanges.last().runId)
        ended.value = mapOf("b" to "r-b", "a" to "r-a")
        show("a", TaskState.Succeeded("12"))
        assertEquals("r-a", vm.ui.value.exchanges.last().runId)
    }

    // The run number is attached while running ("Run process" can be entered on the spot), taken from the conversation the card is in, not from the one the service is showing
    @Test fun runningCardUsesItsOwnConversationsLiveRunId() = runTest {
        val live = mutableMapOf<String, String>()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), serviceBusy = MutableStateFlow(true),
            endedRunIds = MutableStateFlow(mapOf("a" to "r-a")), liveRunId = { live[it] },
            parallelFlag = { true }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        vm.switchTo("a")
        assertTrue(vm.send("Settings version number", ok))
        live["b"] = "r-b"
        show("a", TaskState.Running(0, "Getting ready"))
        assertNull("This conversation task has no run number yet: do not borrow one from another conversation", vm.ui.value.exchanges.last().runId)
        live["a"] = "r-a"
        show("a", TaskState.Running(1, "Opening Settings"))
        assertEquals("r-a", vm.ui.value.exchanges.last().runId)
        show("a", TaskState.Succeeded("12"))
        assertEquals("r-a", vm.ui.value.exchanges.last().runId)
    }

    // The switch is turned on only after the interface was built: it is re-read when a task starts, without rebuilding the interface
    @Test fun parallelFlagReadWhenStarting() = runTest {
        var flag = false
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            parallelFlag = { flag }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        flag = true
        assertTrue(vm.send("Settings version number", ok))
        assertEquals("start:Settings version number", calls.last())
        val first = vm.ui.value.conversationId
        active.value = listOf(first!!)
        runCurrent()
        // A second one can be started in the new conversation
        vm.newConversation()
        assertTrue(vm.ui.value.conversationId != first)
        assertTrue(vm.send("Create an alarm", ok))
        assertEquals("start:Create an alarm", calls.last())
    }

    // The switch is re-read when switching conversations too
    @Test fun parallelFlagReadWhenSwitching() = runTest {
        var flag = false
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()),
            parallelFlag = { flag }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        active.value = listOf("b")
        runCurrent()
        flag = true
        vm.openConversation("b")
        // In parallel mode switching to a conversation with a running task makes the service show it
        assertTrue("show:b" in calls)
    }

    // Whether there is a screen is also per task: when what is shown is another conversation's task it does not enter this card
    @Test fun otherConversationsScreenStaysOut() = runTest {
        val screen = MutableStateFlow(true)
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, ConversationStore(tmp.newFolder()), screenOpen = screen,
            parallelFlag = { true }, shownTask = shown, activeConversations = active,
        ).also { runCurrent() }
        vm.switchTo("a")
        // Another conversation's task has a screen open: the new task has no screen yet, so no picture-in-picture
        assertTrue(vm.send("Settings version number", ok))
        assertFalse(vm.ui.value.pip.visible)
        show("b", TaskState.Running(1, "Viewing the screen"))
        runCurrent()
        show("a", TaskState.Running(1, "Opening Settings"))
        runCurrent()
    }

    // On a real device the UI thread is scheduled immediately: as soon as the service changes the display the state is delivered on the spot. Switch away and back to a conversation still running,
    // the original words of that exchange, the steps (including those during the time away) and the files must all be there, without starting a new one with empty original words
    @Test fun switchingBackRestoresTheRunningExchange() = runTest {
        val runStates = mapOf("a" to MutableStateFlow<TaskState>(TaskState.Running(0, "")), "b" to MutableStateFlow<TaskState>(TaskState.Running(0, "")))
        val fileA = com.ganguydhrubo.aira.chat.SharedFile("a.csv", 1, "Download/Aira/a.csv", "content://media/1")
        val runFiles = mapOf("a" to listOf(fileA), "b" to emptyList())
        val goals = mapOf("a" to "First task", "b" to "Second task")
        val files = MutableStateFlow<List<com.ganguydhrubo.aira.chat.SharedFile>>(emptyList())
        // Same as the service: when the display changes, copy the files first and then the state carrying the conversation number
        val immediate = object : TaskActions by actions {
            override fun show(conversationId: String) {
                files.value = runFiles.getValue(conversationId)
                shown.value = conversationId to runStates.getValue(conversationId).value
            }
        }
        fun publish(c: String, s: TaskState) {
            runStates.getValue(c).value = s
            if (shown.value?.first == c) shown.value = c to s
        }
        val ui = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler))
        val vm = ChatViewModel(
            ui, state, stage, immediate, ConversationStore(tmp.newFolder()), serviceBusy = MutableStateFlow(true),
            parallelFlag = { true }, shownTask = shown, activeConversations = active, runGoal = goals::get, runState = runStates::get,
            sharedFiles = files,
        )
        vm.switchTo("a")
        assertTrue(vm.send("First task", ok))
        active.value = listOf("a")
        immediate.show("a")
        publish("a", TaskState.Running(1, "Opening Settings", "phone_launch_app"))

        // Switch to b, which has no task, and start the second task: a's exchange is put aside and a keeps running
        vm.switchTo("b")
        assertTrue(vm.send("Second task", ok))
        active.value = listOf("a", "b")
        immediate.show("b")
        publish("b", TaskState.Running(1, "Viewing the screen"))
        publish("a", TaskState.Running(2, "Tapping the version number", "phone_tap", reason = "Tapping the version number"))
        assertEquals("Second task", vm.ui.value.exchanges.last().goal)

        vm.switchTo("a")
        val ex = vm.ui.value.exchanges.last()
        assertEquals("First task", ex.goal)
        assertEquals(listOf(fileA), ex.files)
        // a's progress is still recorded while switched away
        assertEquals("Tapping the version number", ex.line)
        assertEquals(ExchangeStatus.Working, ex.status)
        assertEquals(1, vm.ui.value.exchanges.size)
    }

    @Test fun withdrawRemovesOnlyTheUnprocessedMessage() = runTest {
        val vm = vm()
        vm.send("Current task", ok)
        emit(TaskState.Running(1, "Working"))
        steerFlow.value = listOf(SteerNote("s1", "Withdraw this", SteerState.Pending), SteerNote("s2", "Keep this", SteerState.Pending))
        runCurrent()
        assertTrue(vm.withdrawSteer("s1"))
        assertEquals(listOf(SteerState.Withdrawn, SteerState.Pending), vm.ui.value.exchanges.single().steers.map { it.state })
        assertFalse(vm.withdrawSteer("s1"))
        assertEquals(1, calls.count { it == "withdraw:s1" })
        assertEquals("Keep this", vm.ui.value.exchanges.single().steers.last().text)
    }

    @Test fun queuedTrayFollowsStoreAndHidesClaimedAndFallback() = runTest {
        val vm = vm()
        vm.send("Current task", ok)
        emit(TaskState.Running(1, "Working"))
        followUpFlow.value = listOf(QueuedFollowUp("q1", vm.ui.value.conversationId!!, "Next thing"))
        runCurrent()
        val item = vm.ui.value.queued.single()
        // The service takes it away: the queue strip is hidden
        followUpFlow.value = listOf(item.copy(claimed = true))
        runCurrent()
        assertTrue(vm.ui.value.queued.isEmpty())
        // fallback is not shown by the queue strip (left to the "Next thing" on the interjection row)
        followUpFlow.value = listOf(item.copy(claimed = false, source = QueuedSource.Fallback))
        runCurrent()
        assertTrue(vm.ui.value.queued.isEmpty())
        // Another conversation's queue is not mixed in
        followUpFlow.value = listOf(item.copy(conversationId = "other"))
        runCurrent()
        assertTrue(vm.ui.value.queued.isEmpty())
    }

    @Test fun cancelAndEditQueuedUseTheServiceAndRestoreText() = runTest {
        val vm = vm()
        vm.send("Current task", ok)
        emit(TaskState.Running(1, "Working"))
        val cid = vm.ui.value.conversationId!!
        followUpFlow.value = listOf(QueuedFollowUp("q1", cid, "Take this back"))
        runCurrent()
        val id = vm.ui.value.queued.single().id
        assertEquals("Take this back", vm.editQueued(id))
        assertTrue(vm.ui.value.queued.isEmpty())
        assertTrue(calls.contains("cancelQueued:$id"))

        followUpFlow.value = listOf(QueuedFollowUp("q2", cid, "Cancel this"))
        runCurrent()
        val cancelId = vm.ui.value.queued.single().id
        assertTrue(vm.cancelQueued(cancelId))
        assertTrue(vm.ui.value.queued.isEmpty())
    }

    @Test fun stopKeepsExplicitQueue() = runTest {
        val vm = vm()
        vm.send("Current task", ok)
        emit(TaskState.Running(1, "Working"))
        followUpFlow.value = listOf(QueuedFollowUp("q1", vm.ui.value.conversationId!!, "Next thing"))
        runCurrent()
        vm.cancel()
        assertEquals(listOf("Next thing"), vm.ui.value.queued.map { it.text })
    }


    @Test fun editingRestoresQuoteAndTextWithoutOverwritingAnotherQuote() = runTest {
        val vm = vm()
        vm.send("Current task", ok)
        emit(TaskState.Running(1, "Working"))
        val quote = QuoteMessage.Quote(QuoteMessage.From.Aira, "Rain tomorrow")
        steerFlow.value = listOf(SteerNote("s1", QuoteMessage.compose(quote, "Change this sentence"), SteerState.Pending))
        runCurrent()
        vm.quote(QuoteMessage.From.You, "Quote being written")
        assertNull(vm.editSteer("s1"))
        vm.clearQuote()
        assertEquals("Change this sentence", vm.editSteer("s1"))
        assertEquals(quote, vm.ui.value.quote)
        assertEquals(SteerState.Withdrawn, vm.ui.value.exchanges.single().steers.single().state)
    }

    @Test fun failedWithdrawalDoesNotPretendTheModelMissedTheMessage() = runTest {
        val vm = vm()
        vm.send("Current task", ok)
        emit(TaskState.Running(1, "Working"))
        steerFlow.value = listOf(SteerNote("s1", "Model just took it", SteerState.Pending))
        runCurrent()
        canWithdraw = false
        assertNull(vm.editSteer("s1"))
        assertEquals(SteerState.Pending, vm.ui.value.exchanges.single().steers.single().state)
        assertNull(vm.ui.value.quote)
        steerFlow.value = listOf(SteerNote("s1", "Model just took it", SteerState.Joined))
        runCurrent()
        assertFalse(vm.withdrawSteer("s1"))
        assertEquals(SteerState.Joined, vm.ui.value.exchanges.single().steers.single().state)
    }

    // Words added from the computer also show in the conversation, but long press gives no withdraw or edit, and calling it directly cannot withdraw it either, so the service is not asked
    @Test fun remoteSteersOfferNoWithdrawOrEdit() = runTest {
        val vm = vm()
        vm.send("Current task", ok)
        emit(TaskState.Running(1, "Working"))
        val local = "s1"
        steerFlow.value = listOf(SteerNote(local, "Phone interjection", SteerState.Received), SteerNote("r", "Computer addition", SteerState.Received, remote = true))
        runCurrent()
        val exchanges = vm.ui.value.exchanges
        assertEquals(listOf(false, true), exchanges.single().steers.map { it.remote })
        assertNull(withdrawableSteer(exchanges, "m0-r"))
        assertEquals(local, withdrawableSteer(exchanges, "m0-$local")?.id)
        assertFalse(vm.withdrawSteer("r"))
        assertNull(vm.editSteer("r"))
        assertFalse(calls.any { it == "withdraw:r" })
        assertEquals(SteerState.Received, vm.ui.value.exchanges.single().steers.last().state)
    }

    // Words interjected by the floating capsule with the screen, or by the browser page with a page description, also show in the conversation: fetching back to edit would put the marker's original text into the input box, so only withdraw is given, not edit
    @Test fun steersWithAScreenOrAPageCanOnlyBeWithdrawn() = runTest {
        val vm = vm()
        vm.send("Current task", ok)
        emit(TaskState.Running(1, "Working"))
        val screen = UserScreenMessage.compose("s1", "What is this button for")
        val page = AttachedPage.compose(AttachedPage.Page("https://example.com/a", "Title", "Selected passage"), "What does this passage mean")
        steerFlow.value = listOf(SteerNote("s", screen, SteerState.Received), SteerNote("p", page, SteerState.Received))
        runCurrent()
        assertEquals("s", withdrawableSteer(vm.ui.value.exchanges, "m0-s")?.id)
        assertFalse(editableSteer(screen))
        assertFalse(editableSteer(page))
        assertNull(vm.editSteer("s"))
        assertNull(vm.editSteer("p"))
        assertFalse(calls.any { it.startsWith("withdraw:") })
        assertTrue(vm.withdrawSteer("p"))
        assertEquals(listOf(SteerState.Received, SteerState.Withdrawn), vm.ui.value.exchanges.single().steers.map { it.state })
        // Ones with only words and a quote can be edited as before
        assertTrue(editableSteer("Change this sentence"))
        assertTrue(editableSteer(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, "Rain tomorrow"), "Change this sentence")))
    }

    // Words interjected from elsewhere while a task runs (floating capsule and so on) hang under this exchange; where they went is reported back by the service
    @Test fun steerFromElsewhereShowsWhereItWent() = runTest {
        val vm = vm()
        vm.send("Book the meeting room for tomorrow", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        steerFlow.value = listOf(SteerNote("s1", "Change to the day after tomorrow", SteerState.Pending))
        runCurrent()
        var ex = vm.ui.value.exchanges.single()
        assertEquals(listOf("Change to the day after tomorrow"), ex.steers.map { it.text })
        assertNull(steerLabel(ex.steers.single().state))

        // The model got this sentence before its next step
        steerFlow.value = listOf(SteerNote("s1", "Change to the day after tomorrow", SteerState.Joined))
        runCurrent()
        assertEquals("Added to the current task", steerLabel(vm.ui.value.exchanges.single().steers.single().state))

        // Another sentence was interjected and the task then ended: this one did not reach the task and becomes the next thing
        steerFlow.value = listOf(SteerNote("s1", "Change to the day after tomorrow", SteerState.Joined), SteerNote("s2", "Also book lunch", SteerState.Pending))
        runCurrent()
        emit(TaskState.Succeeded("Booked"))
        ex = vm.ui.value.exchanges.single()
        assertEquals(listOf(SteerState.Joined, SteerState.Next), ex.steers.map { it.state })
        assertEquals("The current task has ended; queued as the next one", steerLabel(ex.steers.last().state))
        assertEquals(1, vm.ui.value.exchanges.size)
    }

    // An interjection interrupted the reply being written: that text is reported back with the interjection's destination and hangs on the interjection; it is not lost when the state changes later
    @Test fun interruptedReplyStaysWithItsSteer() = runTest {
        val vm = vm()
        vm.send("Check the weather for today", ok)
        emit(TaskState.Running(1, "", preview = "Sunny today, high of"))
        steerFlow.value = listOf(SteerNote("s1", "Change to checking tomorrow", SteerState.Pending))
        runCurrent()

        steerFlow.value = listOf(SteerNote("s1", "Change to checking tomorrow", SteerState.Joined, interrupted = "Sunny today, high of"))
        emit(TaskState.Running(2, ""))
        val note = vm.ui.value.exchanges.single().steers.single()
        assertEquals("Sunny today, high of", note.interrupted)
        assertEquals(SteerState.Joined, note.state)

        steerFlow.value = listOf(SteerNote("s1", "Change to checking tomorrow", SteerState.Joined))
        runCurrent()
        assertEquals("Sunny today, high of", vm.ui.value.exchanges.single().steers.single().interrupted)
    }

    // The task's inbox echoes "Received, will adjust the current task in the next step" as soon as it takes it in; when the task ends here it is treated like one not yet delivered, as the next thing
    @Test fun receivedSteerIsShownAtOnceAndBecomesNextIfTheRunEnds() = runTest {
        val vm = vm()
        vm.send("Book the meeting room for tomorrow", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        steerFlow.value = listOf(SteerNote("s1", "Change to the day after tomorrow", SteerState.Received))
        runCurrent()
        val note = vm.ui.value.exchanges.single().steers.single()
        assertEquals(SteerState.Received, note.state)
        assertEquals("Got it — the next step will adjust the current task", steerLabel(note.state))
        emit(TaskState.Succeeded("Booked"))
        assertEquals(SteerState.Next, vm.ui.value.exchanges.single().steers.single().state)
    }

    @Test fun stopCancelsReceivedSteersToo() = runTest {
        val vm = vm()
        vm.send("Book the meeting room for tomorrow", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        steerFlow.value = listOf(SteerNote("s1", "Change to the day after tomorrow", SteerState.Received))
        runCurrent()
        vm.cancel()
        assertEquals(SteerState.Cancelled, vm.ui.value.exchanges.single().steers.single().state)
    }

    // The service reports the destination only after the end: it is still applied to that exchange
    @Test fun lateSteerOutcomeStillLandsOnItsExchange() = runTest {
        val vm = vm()
        vm.send("Track the parcel", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        steerFlow.value = listOf(SteerNote("s1", "Only look at carrier A", SteerState.Pending))
        runCurrent()
        emit(TaskState.Failed("The network dropped", FailKind.Environment))
        steerFlow.value = listOf(SteerNote("s1", "Only look at carrier A", SteerState.Next))
        runCurrent()
        assertEquals(SteerState.Next, vm.ui.value.exchanges.single().steers.single().state)
    }

    // An action that did not work only says it did not work, and the error code is not shown to people
    @Test fun failedActionHidesErrorCode() = runTest {
        val vm = vm()
        vm.send("Send a message", ok)
        emit(TaskState.Running(1, "", "phone_tap"))
        did(1, "act", "phone_tap", "com.chat", "ref_expired", failed = true)
        val row = vm.ui.value.exchanges.single().steps.single()
        assertEquals("Tap · Chat", row.title)
        assertEquals("Failed", row.subtitle)
        assertFalse(row.toString().contains("ref_expired"))
    }

    // Asked to remember, it declined by the rules (not said by you in person, sensitive, not clearly asked to change): this is not a fault, so it does not say "didn't work", it says declined and the reason; tools use the names shown in the interface
    @Test fun declinedMemoryWriteSaysWhyInsteadOfFailed() = runTest {
        val vm = vm()
        vm.send("Summarize a few points into memory", ok)
        emit(TaskState.Running(1, "", "memory_save"))
        did(1, "observe", "memory_save", null, "content_not_from_user", failed = true)
        did(2, "observe", "memory_save", null, "sensitive", failed = true)
        did(3, "observe", "memory_edit", null, "edit_not_requested", failed = true)
        did(4, "observe", "memory_edit", null, "not_found", failed = true)
        val rows = vm.ui.value.exchanges.single().steps
        assertEquals(listOf("Write to memory", "Write to memory", "Edit memory", "Edit memory"), rows.map { it.title })
        assertEquals(listOf("Not written: not your own words", "Not written: sensitive information", "Not changed: you did not ask for it", "Failed"), rows.map { it.subtitle })
        assertFalse(rows.toString().contains("content_not_from_user") || rows.toString().contains("memory_save"))
        // Opening a step and the run process page use the same wording
        assertEquals("Not written: not your own words", ChatCopy.effectLabel("quote_not_from_user"))
        assertEquals("Failed", ChatCopy.effectLabel("memory_full"))
        // "Let Aira summarise and remember by itself" is on, but this sentence did not ask it to remember
        assertEquals("Not written: this message did not ask Aira to remember", ChatCopy.effectLabel("inference_not_requested"))
    }

    // Interjections not yet handed to the task at stop are all voided and marked cancelled
    @Test fun stopCancelsPendingSteers() = runTest {
        val vm = vm()
        vm.send("Track the parcel", ok)
        emit(TaskState.Running(1, "", "phone_launch_app"))
        steerFlow.value = listOf(SteerNote("s1", "Only look at carrier A", SteerState.Pending))
        runCurrent()
        vm.cancel()
        assertEquals("cancel", calls.last())
        assertEquals(SteerState.Cancelled, vm.ui.value.exchanges.single().steers.single().state)
        assertEquals("Cancelled", steerLabel(SteerState.Cancelled))
        emit(TaskState.Cancelled)
        assertEquals(SteerState.Cancelled, vm.ui.value.exchanges.single().steers.single().state)
    }

    // A quote goes out with the next sentence and is cleared once sent; when there is only a quote and no words it is not sent
    @Test fun quoteGoesWithTheNextMessage() = runTest {
        val vm = vm()
        vm.quote(QuoteMessage.From.Aira, "  Light rain tomorrow ")
        assertEquals(QuoteMessage.Quote(QuoteMessage.From.Aira, "Light rain tomorrow"), vm.ui.value.quote)
        assertFalse(vm.send("  ", ok))
        assertTrue(calls.isEmpty())

        assertTrue(vm.send("Do I need an umbrella then", ok))
        val goal = "> [Quoting your earlier reply]\n> Light rain tomorrow\n\nDo I need an umbrella then"
        assertEquals(listOf("start:$goal"), calls)
        assertEquals(goal, vm.ui.value.exchanges.single().goal)
        assertNull(vm.ui.value.quote)

        // Quote removed: only the words are sent as usual
        emit(TaskState.Succeeded("Yes, bring one"))
        vm.quote(QuoteMessage.From.Aira, "x")
        vm.clearQuote()
        vm.send("A bit faster", ok)
        assertEquals("start:A bit faster", calls.last())
    }

    // A quote belongs only to the conversation on screen: cleared when switching conversation or opening a new one
    @Test fun quoteIsDroppedWhenTheConversationChanges() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("Check the weather", "Sunny", "succeeded"))
        val vm = vm(store)
        vm.quote(QuoteMessage.From.Aira, "Sunny")
        vm.openConversation(id)
        assertNull(vm.ui.value.quote)
        vm.quote(QuoteMessage.From.Aira, "Sunny")
        vm.newConversation()
        assertNull(vm.ui.value.quote)
    }

    // A saved sentence with a quote comes back as it was on reopening (the interface draws the quoted one from it); old sentences have no quote
    @Test fun quotedTurnsSurviveReopening() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        val quoted = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, "Sunny"), "What about the day after tomorrow")
        store.append(id, Turn("Check the weather", "Sunny", "succeeded"))
        store.append(id, Turn(quoted, "Cloudy", "succeeded", steers = listOf(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, "Check the weather"), "Also check the wind"))))
        val vm = vm(store)
        vm.openConversation(id)
        val (old, new) = vm.ui.value.exchanges
        assertNull(QuoteMessage.parse(old.goal).quote)
        assertEquals("Check the weather", QuoteMessage.parse(old.goal).words)
        assertEquals(QuoteMessage.Quote(QuoteMessage.From.Aira, "Sunny"), QuoteMessage.parse(new.goal).quote)
        assertEquals("What about the day after tomorrow", QuoteMessage.parse(new.goal).words)
        assertEquals("Also check the wind", QuoteMessage.parse(new.steers.single().text).words)
        assertEquals("Check the weather", ChatCopy.title(vm.ui.value.exchanges))
    }

    // Interjections handed to the task are saved with that turn: after reopening or restarting they still show under that turn
    @Test fun joinedSteersSurviveReopening() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("Book a meeting room", "Booked", "succeeded", steers = listOf("A bigger one please")))
        val vm = vm(store)
        vm.openConversation(id)
        val ex = vm.ui.value.exchanges.single()
        assertEquals(listOf("A bigger one please"), ex.steers.map { it.text })
        assertEquals("Added to the current task", steerLabel(ex.steers.single().state))
    }

    // The reply cut off by an interjection is also saved with that turn and still hangs on that interjection on reopening; an uninterrupted one has none
    @Test fun interruptedRepliesSurviveReopening() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("Check the weather", "Cloudy tomorrow", "succeeded", steers = listOf("Change to checking tomorrow", "Also check the day after tomorrow"), interruptedReplies = listOf("Sunny today", "")))
        val vm = vm(store)
        vm.openConversation(id)
        assertEquals(listOf("Sunny today", null), vm.ui.value.exchanges.single().steers.map { it.interrupted })
    }

    // A reply already finished before the interjection: reported back with the interjection's destination, and not lost when the state changes later; after saving and reopening it still hangs on that interjection
    @Test fun finishedReplyStaysWithItsSteer() = runTest {
        val vm = vm()
        vm.send("Check the weather for today", ok)
        emit(TaskState.Running(1, "", preview = "Sunny today, high of 25 degrees."))
        steerFlow.value = listOf(SteerNote("s1", "Change to checking tomorrow", SteerState.Pending))
        runCurrent()
        steerFlow.value = listOf(SteerNote("s1", "Change to checking tomorrow", SteerState.Joined, finished = "Sunny today, high of 25 degrees."))
        emit(TaskState.Running(2, ""))
        steerFlow.value = listOf(SteerNote("s1", "Change to checking tomorrow", SteerState.Joined))
        runCurrent()
        assertEquals("Sunny today, high of 25 degrees.", vm.ui.value.exchanges.single().steers.single().finished)
    }

    @Test fun finishedRepliesSurviveReopening() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("Check the weather", "Cloudy tomorrow", "succeeded", steers = listOf("Change to checking tomorrow", "Also check the day after tomorrow"), finishedReplies = listOf("Sunny today", "")))
        val vm = vm(store)
        vm.openConversation(id)
        assertEquals(listOf("Sunny today", null), vm.ui.value.exchanges.single().steers.map { it.finished })
    }

    // ---- Tasks started elsewhere (floating capsule, scheduled tasks) and saved turns ----

    /** The switch is off, and the service's state carries the conversation number ([shown]). */
    private fun TestScope.taggedVm(store: ConversationStore, endedRunId: MutableStateFlow<String?> = MutableStateFlow(null)) = ChatViewModel(
        backgroundScope, state, stage, actions, store, endedRunId = endedRunId,
        shownTask = shown, activeConversations = active, runGoal = { if (it == "a") "Said in the capsule" else null }, steers = steerFlow, activities = acts,
    ).also { runCurrent() }

    /** The task the service shows changes state: the copy with the number is written first, as in the service. */
    private fun TestScope.serve(conversationId: String, s: TaskState) {
        shown.value = conversationId to s
        state.value = s
        runCurrent()
    }

    // A turn finished elsewhere and saved into the on-screen conversation: filled in on the spot, only one
    @Test fun turnSavedElsewhereAppearsOnce() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded", runId = "r1"))
        val vm = vm(store)
        vm.openConversation("a")
        store.append("a", Turn("Book a meeting room", "Booked", "succeeded", runId = "r2", steers = listOf("A bigger one please")))
        runCurrent()
        assertEquals(listOf("Check the weather", "Book a meeting room"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf("A bigger one please"), vm.ui.value.exchanges.last().steers.map { it.text })
        // The turn was changed afterwards (memory hint added): re-read, no extra one appears
        store.updateTurn("a", "r2") { it.copy(outcome = "Booked on floor 3") }
        runCurrent()
        assertEquals(2, vm.ui.value.exchanges.size)
        assertEquals("Booked on floor 3", (vm.ui.value.exchanges.last().status as ExchangeStatus.Done).answer)
    }

    // A turn saved into another conversation does not move the on-screen one
    @Test fun turnSavedInAnotherConversationLeavesScreenAlone() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded", runId = "r1"))
        val vm = vm(store)
        vm.openConversation("a")
        val before = vm.ui.value
        store.append("b", Turn("Book a meeting room", "Booked", "succeeded", runId = "r2"))
        runCurrent()
        assertEquals(before, vm.ui.value)
    }

    // The task followed here ends and its turn is saved into the conversation: whether saved first or the end reported first, there is only one, and the steps here are kept
    @Test fun ownRunSavedIsNotDuplicated() = runTest {
        val ended = MutableStateFlow<String?>(null)
        for (savedFirst in listOf(false, true)) {
            val store = ConversationStore(tmp.newFolder())
            val vm = taggedVm(store, ended)
            assertTrue(vm.send("Track the parcel", ok))
            val id = vm.ui.value.conversationId!!
            serve(id, TaskState.Running(1, "", "phone_launch_app"))
            did(1, "act", "phone_launch_app", "com.chat")
            val turn = Turn("Track the parcel", "Arrived", "succeeded", runId = "r-$savedFirst")
            ended.value = "r-$savedFirst"
            if (savedFirst) { store.append(id, turn); runCurrent() }
            serve(id, TaskState.Succeeded("Arrived"))
            if (!savedFirst) { store.append(id, turn); runCurrent() }
            val ex = vm.ui.value.exchanges.single()
            assertEquals("r-$savedFirst", ex.runId)
            assertTrue(ex.live)
            assertEquals(1, ex.steps.size)
            assertEquals(ComposerMode.Idle, vm.ui.value.composer)
            acts.value = emptyList()
        }
    }

    // A task started elsewhere in the on-screen conversation: shown as it goes, the original words are the task's own, words interjected elsewhere are attached too; after it ends and is saved there is only one
    @Test fun runStartedElsewhereInThisConversationIsFollowed() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded", runId = "r1"))
        val ended = MutableStateFlow<String?>(null)
        val vm = taggedVm(store, ended)
        vm.openConversation("a")
        active.value = listOf("a")
        serve("a", TaskState.Running(1, "Opening Settings"))
        assertEquals(listOf("Check the weather", "Said in the capsule"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
        steerFlow.value = listOf(SteerNote("m1", "Only look at carrier A", SteerState.Joined))
        runCurrent()
        assertEquals(listOf("Only look at carrier A"), vm.ui.value.exchanges.last().steers.map { it.text })
        ended.value = "r2"
        serve("a", TaskState.Succeeded("Done"))
        store.append("a", Turn("Said in the capsule", "Done", "succeeded", runId = "r2", steers = listOf("Only look at carrier A")))
        runCurrent()
        assertEquals(listOf("Check the weather", "Said in the capsule"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf("Only look at carrier A"), vm.ui.value.exchanges.last().steers.map { it.text })
    }

    // Opening (or returning to) a conversation that has a running task not yet followed here: connected on the spot, without waiting for the next state change
    @Test fun openingOrRefreshingAttachesActiveRun() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = taggedVm(store)
        active.value = listOf("a")
        shown.value = "a" to TaskState.Running(2, "Viewing the screen")
        vm.openConversation("a")
        assertTrue("show:a" in calls)
        assertEquals("Said in the capsule", vm.ui.value.exchanges.single().goal)
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)

        // On returning to the foreground connect once more: already following, no new one is started
        vm.refresh()
        assertEquals(1, vm.ui.value.exchanges.size)
    }

    // While the switch is off, another conversation's task is not attached to the on-screen conversation; when the task followed here is replaced in the display, the service is made to show it again
    @Test fun serialRunInAnotherConversationIsNotAttached() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded", runId = "r1"))
        val vm = taggedVm(store)
        vm.openConversation("a")
        active.value = listOf("b")
        serve("b", TaskState.Running(1, "Opening Settings"))
        assertEquals(listOf("Check the weather"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(ComposerMode.Idle, vm.ui.value.composer)
        serve("b", TaskState.Succeeded("Done"))
        assertEquals(1, vm.ui.value.exchanges.size)

        assertTrue(vm.send("Track the parcel", ok))
        active.value = listOf("a")
        serve("a", TaskState.Running(1, "", "phone_launch_app"))
        calls.clear()
        // A scheduled task is queued in conversation b, and the service showed it
        active.value = listOf("a", "b")
        serve("b", TaskState.Held(GateReason.queued("Queued: 1 task ahead")))
        assertEquals(listOf("show:a"), calls)
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.last().status)
    }

    // A task connected while there is no conversation yet: shown together with the turns saved for that conversation, and ones saved later also match up
    @Test fun adoptingARunLoadsItsConversation() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded", runId = "r1"))
        val vm = taggedVm(store)
        active.value = listOf("a")
        serve("a", TaskState.Running(1, "Opening Settings"))
        assertEquals("a", vm.ui.value.conversationId)
        assertEquals(listOf("Check the weather", "Said in the capsule"), vm.ui.value.exchanges.map { it.goal })
    }

    // ---- A task started elsewhere, in the service's real order: shown first (state sent out), then registered in the task list ----

    private val goals = mutableMapOf<String, String>()
    private val endedRun = MutableStateFlow<String?>(null)

    private fun TestScope.registryVm(store: ConversationStore, parallel: Boolean) = ChatViewModel(
        backgroundScope, state, stage, actions, store, appLabel = { if (it == "com.chat") "Chat" else it }, endedRunId = endedRun, parallelFlag = { parallel },
        shownTask = shown, activeConversations = active, runGoal = goals::get, steers = steerFlow, activities = acts,
    ).also { runCurrent() }

    /** The service starts a task: it is shown first (numbered state, state), and only then registered in the task list (conversation, original words). */
    private fun TestScope.startedElsewhere(conversationId: String, goal: String) {
        val s = TaskState.Running(0, "Getting ready")
        shown.value = conversationId to s
        state.value = s
        runCurrent()
        goals[conversationId] = goal
        active.value = active.value + conversationId
        runCurrent()
    }

    // Words sent elsewhere (floating capsule) in the on-screen conversation: while running, those words and the steps are shown, the same as when sent here
    @Test fun runStartedElsewhereShowsMessageWhileRunning() = runTest {
        for (parallel in listOf(false, true)) {
            val store = ConversationStore(tmp.newFolder())
            store.append("a", Turn("Check the weather", "Sunny", "succeeded", runId = "r1"))
            val vm = registryVm(store, parallel)
            vm.openConversation("a")
            startedElsewhere("a", "Said in the capsule")
            assertEquals("parallel=$parallel", listOf("Check the weather", "Said in the capsule"), vm.ui.value.exchanges.map { it.goal })
            assertEquals(ComposerMode.Busy, vm.ui.value.composer)
            shown.value = "a" to TaskState.Running(1, "Opening Settings", "phone_launch_app")
            state.value = shown.value!!.second
            runCurrent()
            did(1, "act", "phone_launch_app", "com.chat")
            assertEquals(listOf("Open app · Chat"), vm.ui.value.exchanges.last().steps.map { it.text })
            // On returning to the foreground connect once more: no new one is started
            vm.refresh()
            assertEquals(2, vm.ui.value.exchanges.size)
            assertEquals("Said in the capsule", vm.ui.value.exchanges.last().goal)
            endedRun.value = "r2-$parallel"
            serve("a", TaskState.Succeeded("Done"))
            store.append("a", Turn("Said in the capsule", "Done", "succeeded", runId = "r2-$parallel"))
            runCurrent()
            assertEquals(listOf("Check the weather", "Said in the capsule"), vm.ui.value.exchanges.map { it.goal })
            active.value = emptyList(); acts.value = emptyList(); goals.clear(); calls.clear()
        }
    }

    // Connecting a task started elsewhere while there is no conversation on screen: those words are there too
    @Test fun adoptedRunShowsItsMessage() = runTest {
        val vm = registryVm(ConversationStore(tmp.newFolder()), parallel = false)
        startedElsewhere("a", "Said in the capsule")
        assertEquals("a", vm.ui.value.conversationId)
        assertEquals(listOf("Said in the capsule"), vm.ui.value.exchanges.map { it.goal })
    }

    // A task started elsewhere in a new conversation: the drawer lists it under in progress; opening it (back to Aira) shows those words and the running state
    @Test fun runInNewConversationElsewhereOpensWithMessage() = runTest {
        for (parallel in listOf(false, true)) {
            val store = ConversationStore(tmp.newFolder())
            store.append("a", Turn("Check the weather", "Sunny", "succeeded", runId = "r1"))
            val vm = registryVm(store, parallel)
            vm.openConversation("a")
            startedElsewhere("n", "Said in a new conversation")
            assertEquals(listOf("Check the weather"), vm.ui.value.exchanges.map { it.goal })
            assertEquals(listOf("n"), vm.otherRunning.value)
            val sections = drawerSections(store.list(), CurrentConversation("a", false, "Check the weather", ""), vm.otherRunning.value, vm::runningGoal, vm.canSwitch(), 0L)
            assertEquals(listOf("Said in a new conversation"), sections.running.map { it.title })
            vm.openConversation("n")
            assertEquals("n", vm.ui.value.conversationId)
            assertEquals(listOf("Said in a new conversation"), vm.ui.value.exchanges.map { it.goal })
            assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)
            serve("n", TaskState.Succeeded("Done"))
            active.value = emptyList(); goals.clear(); calls.clear()
        }
    }

    // The answer being grown sits after interjections already handed to the model and before those not yet handed to it
    @Test fun draftSitsBetweenJoinedAndWaitingSteers() {
        val joined = SteerNote("a", "Change to tomorrow", SteerState.Joined)
        val received = SteerNote("b", "Keep it short", SteerState.Received)
        val pending = SteerNote("c", "Make it simpler", SteerState.Pending)
        assertEquals(listOf(joined) to listOf(received, pending), steersAroundDraft(listOf(joined, received, pending)))
        assertEquals(listOf(joined) to emptyList<SteerNote>(), steersAroundDraft(listOf(joined)))
        assertEquals(emptyList<SteerNote>() to listOf(received), steersAroundDraft(listOf(received)))
    }
    /** Still working while waiting for another task to release the App: the progress row says who it is waiting for, and it counts neither as paused nor as needing you. */
    @Test fun waitingForAnotherTasksAppIsStillWorking() = runTest {
        val vm = vm()
        vm.send("Message Alex", ok)
        emit(TaskState.Running(2, "Opening Chat", tool = "phone_launch_app", progress = com.ganguydhrubo.aira.core.agent.RunProgress.WaitingForApp("Chat")))
        val ex = vm.ui.value.exchanges.single()
        assertEquals(ExchangeStatus.Working, ex.status)
        assertEquals("Waiting for another task to finish with Chat", ex.line)
        assertEquals(ComposerMode.Busy, vm.ui.value.composer)
    }

    /** As soon as a screen opens the small window floats out; after the user closes it only a small button remains, and the task keeps running. */
    @Test fun smallWindowCanBeClosedForThisTask() = runTest {
        val open = MutableStateFlow(false)
        val vm = vmWithScreen(open)
        vm.send("Open Settings and check the battery", ok)
        emit(TaskState.Running(0, "Getting ready"))
        assertFalse("Does not float out before a screen is opened", vm.ui.value.pip.visible)
        open.value = true
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        assertFalse(vm.ui.value.pip.closed)

        vm.closePip()
        assertTrue("A small button remains after closing", vm.ui.value.pip.visible)
        assertTrue(vm.ui.value.pip.closed)
        assertEquals(ExchangeStatus.Working, vm.ui.value.exchanges.single().status)
        // Later progress does not make it float out again by itself
        emit(TaskState.Running(1, "Tapped Settings"))
        assertTrue(vm.ui.value.pip.closed)

        vm.reopenPip()
        assertFalse("Tap the small button to open it again", vm.ui.value.pip.closed)
    }

    @Test fun pipSoundButtonAlwaysDispatchesRealActionAndDoesNotInventState() = runTest {
        val vm = vm()
        vm.send("Open the video", ok)
        val id = vm.ui.value.conversationId!!
        calls.clear()
        val before = vm.ui.value.pip
        // The direction is set by the task's real audio record (restore / mute again); the interface sends only the real action each time and does not keep a switch state itself
        vm.togglePipSound()
        vm.togglePipSound()
        assertEquals(listOf("toggle-sound@$id", "toggle-sound@$id"), calls)
        assertEquals(before, vm.ui.value.pip)
    }

    /** Takeover needed while the small window is closed: it does not pop open by itself, but the small button takes on the look of "needs you", and what you must do is still in the conversation card. */
    @Test fun closedSmallWindowStillSignalsWhenItNeedsYou() = runTest {
        val open = MutableStateFlow(false)
        val vm = vmWithScreen(open)
        vm.send("Pay", ok)
        emit(TaskState.Running(0, "Getting ready"))
        open.value = true
        runCurrent()
        vm.closePip()
        emit(TaskState.WaitingTakeover("payment", "You need to pay"))
        val pip = vm.ui.value.pip
        assertTrue(pip.visible)
        assertTrue(pip.closed)
        assertFalse("A takeover does not pop it open while closed", pip.expanded)
        assertEquals(PipMode.NeedsYou, pip.mode)
        assertTrue(vm.ui.value.exchanges.single().status is ExchangeStatus.NeedsTakeover)
    }

    /** Closing affects only that one task: the next task floats out the small window as usual. */
    @Test fun closingTheSmallWindowOnlyLastsForThatTask() = runTest {
        val open = MutableStateFlow(false)
        val vm = vmWithScreen(open)
        vm.send("Open Settings and check the battery", ok)
        emit(TaskState.Running(0, "Getting ready"))
        open.value = true
        runCurrent()
        vm.closePip()
        emit(TaskState.Succeeded("Battery 80%"))
        open.value = false
        advanceTimeBy(ChatViewModel.DONE_LINGER_MS + 1)
        runCurrent()

        vm.send("Check storage too", ok)
        emit(TaskState.Running(0, "Getting ready"))
        open.value = true
        runCurrent()
        assertTrue(vm.ui.value.pip.visible)
        assertFalse(vm.ui.value.pip.closed)
    }

    // ---------- Which conversation the capsule follows ----------
    // The capsule does not look at who last wrote the conversation file, but at which conversation the interface is in right now: each of these three changes tells it once.

    @Test fun newChatTellsTheCapsuleItIsAFreshOne() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = vm(store)
        assertEquals(null, store.currentChat())
        vm.newConversation()
        assertEquals(CurrentChat.Fresh, store.currentChat())
    }

    @Test fun openingAConversationTellsTheCapsuleWhichOne() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("c-old", Turn("Check the weather", "Sunny", "succeeded"))
        val vm = vm(store)
        vm.openConversation("c-old")
        assertEquals(CurrentChat.Open("c-old"), store.currentChat())
    }

    /** The first sentence said in a new conversation fixes the number: the capsule then follows this conversation, not the previous one. */
    @Test fun theFirstMessageInANewChatTellsTheCapsuleItsId() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val vm = vm(store)
        vm.newConversation()
        assertTrue(vm.send("Check the weather", ok))
        val id = vm.ui.value.conversationId
        assertTrue(id != null)
        assertEquals(CurrentChat.Open(id!!), store.currentChat())
        emit(TaskState.Succeeded("Sunny"))
        // After the end it is still this one: the capsule does not jump back to the previous conversation
        assertEquals(CurrentChat.Open(id), store.currentChat())
    }

    /** Only records which two workspaces were copied, and returns the result given in advance. */
    private class FakeBranchWorkspace(var result: BranchCopyResult? = BranchCopyResult(copied = 1)) : BranchWorkspace {
        val calls = mutableListOf<Pair<String, String>>()
        override suspend fun copyInbox(sourceId: String, targetId: String, maxBytes: Long): BranchCopyResult? {
            calls += sourceId to targetId
            return result
        }
    }

    /** Branch from an answer: copy up to and including this turn, add a suffix to the title, switch to the new conversation; the original conversation is unchanged, and the workspace inbox is copied too. */
    @Test fun branchFromCopiesThroughTheTurnAndOpensTheBranch() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("One", "A", "succeeded"))
        store.append(source, Turn("Two", "B", "succeeded"))
        store.append(source, Turn("Three", "C", "succeeded"))
        store.setTitle(source, "Original conversation")
        val workspace = FakeBranchWorkspace()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, store,
            branchWorkspace = workspace, branchTitle = { it + " · Branch" }, clock = { 123L },
        ).also { runCurrent() }
        vm.openConversation(source)

        val target = vm.branchFrom(1)

        assertNotNull(target)
        assertTrue(target != source)
        assertEquals(target, vm.ui.value.conversationId)
        assertEquals(listOf("One", "Two"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf("One", "Two", "Three"), store.turns(source).map { it.userText })
        assertEquals("Original conversation · Branch", store.title(target!!))
        assertEquals(BranchOrigin(source, 1, afterTurn = true, at = 123L), store.branchOrigin(target))
        assertEquals(listOf(source to target), workspace.calls)
    }

    /** When the source conversation has no title the first sentence is used as the base, then the suffix is added. */
    @Test fun branchTitleFallsBackToTheFirstWords() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("Help me sort the invoices", "Done", "succeeded"))
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, store, branchTitle = { it + " · Branch" },
        ).also { runCurrent() }
        vm.openConversation(source)
        val target = vm.branchFrom(0)
        assertNotNull(target)
        assertEquals("Help me sort the invoices · Branch", store.title(target!!))
    }

    /** Task running, input box busy, turn out of range, this turn not finished, no conversation: none of them branch. */
    @Test fun branchFromRefusesRunningBusyAndBadTurns() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("One", "A", "succeeded"))
        val activeNow = MutableStateFlow<List<String>>(emptyList())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = activeNow).also { runCurrent() }
        vm.openConversation(source)

        activeNow.value = listOf(source)
        runCurrent()
        assertTrue(vm.currentRunning())
        assertNull(vm.branchFrom(0))

        activeNow.value = emptyList()
        runCurrent()
        assertFalse(vm.currentRunning())
        assertNull(vm.branchFrom(1))
        assertNull(vm.branchFrom(-1))

        // After a new sentence is sent the input box is busy, so branching is no longer possible
        assertTrue(vm.send("A new sentence", ok))
        assertNull(vm.branchFrom(0))
    }

    /** Workspace over the limit and not copied: the turns still branch as usual, and the interface can get the "Not all attachments were copied" hint. */
    @Test fun branchFromReportsAttachmentsThatDidNotCopy() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("One", "A", "succeeded"))
        val workspace = FakeBranchWorkspace(BranchCopyResult(copied = 0, truncated = true))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, branchWorkspace = workspace).also { runCurrent() }
        vm.openConversation(source)

        assertNotNull(vm.branchFrom(0))
        assertEquals(BranchCopyResult(copied = 0, truncated = true), vm.branchCopy.value)
        vm.clearBranchCopy()
        assertNull(vm.branchCopy.value)
    }

    /** Source conversation file is broken: returns null and does not switch away. */
    @Test fun branchFromFailsWithoutSwitchingWhenTheSourceIsUnreadable() = runTest {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        val source = store.newConversation()
        store.append(source, Turn("One", "A", "succeeded"))
        val vm = vm(store)
        vm.openConversation(source)
        java.io.File(dir, "$source.json").writeText("{not json")

        assertNull(vm.branchFrom(0))
        assertEquals(source, vm.ui.value.conversationId)
    }

    /** Ask again from a user message: copy up to before this turn and return the text to prefill; the original conversation is unchanged and it switches to the new conversation. */
    @Test fun branchBeforeCopiesEarlierTurnsAndReturnsPrefill() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("One", "A", "succeeded"))
        store.append(source, Turn("Two", "B", "succeeded"))
        store.append(source, Turn("Three", "C", "succeeded"))
        store.setTitle(source, "Original conversation")
        val workspace = FakeBranchWorkspace()
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, store,
            branchWorkspace = workspace, branchTitle = { it + " · Branch" }, clock = { 7L },
        ).also { runCurrent() }
        vm.openConversation(source)

        val result = vm.branchBefore(1)

        assertNotNull(result)
        val branch = result!!.conversationId
        assertEquals("Two", result.prefill)
        assertFalse(result.needsReattach)
        assertEquals(listOf("One"), store.turns(branch).map { it.userText })
        assertEquals("Original conversation · Branch", store.title(branch))
        assertEquals(BranchOrigin(source, 1, afterTurn = false, at = 7L), store.branchOrigin(branch))
        assertEquals(branch, vm.ui.value.conversationId)
        assertEquals(listOf("One"), vm.ui.value.exchanges.map { it.goal })
        assertEquals(listOf(source to branch), workspace.calls)
    }

    @Test fun retryRestoresAttachmentsInOrderAndSendsEditedTextWithoutImportingThem() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        val paths = listOf("/workspace/inbox/a.pdf", "/workspace/inbox/b.jpg", "/workspace/inbox/c.jpg")
        store.append(source, Turn(paths.joinToString("\n") { AttachmentLines.line(it, "2 B") }, "OK", "succeeded"))
        val workspace = object : BranchWorkspace {
            override suspend fun copyInbox(sourceId: String, targetId: String, maxBytes: Long) = BranchCopyResult(0)
            override suspend fun copyInboxForRetry(sourceId: String, targetId: String, paths: List<String>, maxBytes: Long) =
                paths.map { RetryAttachmentResult(it, RetryAttachmentStatus.COPIED, 2) }
            override suspend fun checkInboxAttachments(targetId: String, paths: List<String>) =
                paths.map { RetryAttachmentResult(it, RetryAttachmentStatus.COPIED, 2) }
        }
        var imports = 0
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, branchWorkspace = workspace,
            importAttachments = { _, _ -> imports++; ImportResult(emptyList(), emptyList()) }).also { runCurrent() }
        vm.openConversation(source)
        val result = vm.branchBefore(0)!!
        assertEquals("", vm.ui.value.input)
        assertEquals(paths, vm.ui.value.attachments.map { it.workspacePath })
        assertTrue(calls.none { it.startsWith("start:") })
        vm.removeAttachment(vm.ui.value.attachments[1].uri)
        vm.input("Edited question")
        assertTrue(vm.send("Edited question", ok))
        runCurrent()
        assertEquals(0, imports)
        assertEquals("start:Edited question\n${AttachmentLines.line(paths[0], "2 B")}\n${AttachmentLines.line(paths[2], "2 B")}", calls.last { it.startsWith("start:") })
        assertFalse(result.needsReattach)
    }

    @Test fun retryReportsMissingItemsAndKeepsDraftsSeparate() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        val first = "/workspace/inbox/a.pdf"
        val missing = "/workspace/inbox/b.jpg"
        store.append(source, Turn("Original text\n${AttachmentLines.line(first, "2 B")}\n${AttachmentLines.line(missing, "2 B")}", "OK", "succeeded"))
        val workspace = object : BranchWorkspace {
            override suspend fun copyInbox(sourceId: String, targetId: String, maxBytes: Long) = BranchCopyResult(0)
            override suspend fun copyInboxForRetry(sourceId: String, targetId: String, paths: List<String>, maxBytes: Long) =
                listOf(RetryAttachmentResult(first, RetryAttachmentStatus.COPIED, 2), RetryAttachmentResult(missing, RetryAttachmentStatus.MISSING))
        }
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, branchWorkspace = workspace).also { runCurrent() }
        vm.openConversation(source)
        vm.input("Original conversation draft")
        val result = vm.branchBefore(0)!!
        assertEquals(listOf(missing), result.failures.map { it.path })
        assertEquals(listOf(first), vm.ui.value.attachments.map { it.workspacePath })
        vm.openConversation(source)
        assertEquals("Original conversation draft", vm.ui.value.input)
        assertTrue(vm.ui.value.attachments.isEmpty())
        vm.openConversation(result.conversationId)
        assertEquals("Original text", vm.ui.value.input)
        assertEquals(listOf(first), vm.ui.value.attachments.map { it.workspacePath })
    }

    @Test fun retryReportsFailuresForAttachmentsInEarlierTurns() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        val previous = "/workspace/inbox/old.pdf"
        val current = "/workspace/inbox/new.jpg"
        store.append(source, Turn("Before\n${AttachmentLines.line(previous, "2 B")}", "OK", "succeeded"))
        store.append(source, Turn("Now\n${AttachmentLines.line(current, "2 B")}", "OK", "succeeded"))
        val workspace = object : BranchWorkspace {
            override suspend fun copyInbox(sourceId: String, targetId: String, maxBytes: Long) = BranchCopyResult(0)
            override suspend fun copyInboxForRetry(sourceId: String, targetId: String, paths: List<String>, maxBytes: Long): List<RetryAttachmentResult> {
                assertEquals(listOf(current, previous), paths)
                return listOf(RetryAttachmentResult(current, RetryAttachmentStatus.COPIED, 2), RetryAttachmentResult(previous, RetryAttachmentStatus.OVER_LIMIT))
            }
        }
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, branchWorkspace = workspace).also { runCurrent() }
        vm.openConversation(source)
        val result = vm.branchBefore(1)!!
        assertEquals(listOf(previous), result.failures.map { it.path })
        assertEquals(listOf(current), vm.ui.value.attachments.map { it.workspacePath })
    }

    @Test fun retryDoesNotSendWhenRestoredFileDisappears() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        val path = "/workspace/inbox/a.pdf"
        store.append(source, Turn("Looking\n${AttachmentLines.line(path, "2 B")}", "OK", "succeeded"))
        val workspace = object : BranchWorkspace {
            override suspend fun copyInbox(sourceId: String, targetId: String, maxBytes: Long) = BranchCopyResult(0)
            override suspend fun copyInboxForRetry(sourceId: String, targetId: String, paths: List<String>, maxBytes: Long) =
                paths.map { RetryAttachmentResult(it, RetryAttachmentStatus.COPIED, 2) }
            override suspend fun checkInboxAttachments(targetId: String, paths: List<String>) =
                paths.map { RetryAttachmentResult(it, RetryAttachmentStatus.MISSING) }
        }
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, branchWorkspace = workspace).also { runCurrent() }
        vm.openConversation(source)
        vm.branchBefore(0)!!
        assertTrue(vm.send("Looking", ok))
        runCurrent()
        assertTrue(calls.none { it.startsWith("start:") })
        assertEquals("Looking", vm.ui.value.input)
        assertEquals(listOf("a.pdf"), vm.ui.value.rejectedAttachments.map { it.name })
        assertEquals(1, vm.ui.value.attachments.size)
    }

    /** Before the first turn there are no turns: the new conversation is empty; when the original message has attachments a hint to add them again is shown. */
    @Test fun branchBeforeTheFirstTurnIsEmptyAndFlagsAttachments() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("Look at this\n${AttachmentLines.line("/workspace/inbox/a.pdf", "1 KB")}", "OK", "succeeded"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, branchTitle = { it + " · Branch" }).also { runCurrent() }
        vm.openConversation(source)

        val result = vm.branchBefore(0)

        assertNotNull(result)
        assertEquals("Look at this", result!!.prefill)
        assertTrue(result.needsReattach)
        assertTrue(store.turns(result.conversationId).isEmpty())
        assertTrue(store.list().none { it.id == result.conversationId })
        assertEquals(result.conversationId, vm.ui.value.conversationId)
        assertTrue(vm.ui.value.exchanges.isEmpty())
    }

    /** The entry shown in the menu and the check after tapping agree: while this turn is not finished neither entry is shown and the action is not done; likewise while running or busy. */
    @Test fun branchMenuMatchesWhatTheActionAllows() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("One", "A", "succeeded"))
        val activeNow = MutableStateFlow<List<String>>(emptyList())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = activeNow).also { runCurrent() }
        assertNull(vm.branchTurn("r0"))
        assertNull(vm.retryTurn("u0"))
        vm.openConversation(source)

        assertEquals(0, vm.branchTurn("r0"))
        assertEquals(0, vm.retryTurn("u0"))
        assertNull(vm.branchTurn("u0"))
        assertNull(vm.retryTurn("r0"))

        activeNow.value = listOf(source)
        runCurrent()
        assertNull(vm.branchTurn("r0"))
        assertNull(vm.retryTurn("u0"))

        activeNow.value = emptyList()
        runCurrent()
        // After a new sentence is sent: turn 1 is not finished and the input box is busy, so neither entry is shown and the action is not done
        assertTrue(vm.send("A new sentence", ok))
        assertNull(vm.branchTurn("r1"))
        assertNull(vm.retryTurn("u1"))
        assertNull(vm.retryTurn("u0"))
        assertNull(vm.branchBefore(1))
        assertNull(vm.branchFrom(1))
    }

    /** Task running, turn out of range, input box busy: none of them ask again. */
    @Test fun branchBeforeRefusesRunningBusyAndBadTurns() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val source = store.newConversation()
        store.append(source, Turn("One", "A", "succeeded"))
        val activeNow = MutableStateFlow<List<String>>(emptyList())
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = activeNow).also { runCurrent() }
        vm.openConversation(source)

        activeNow.value = listOf(source)
        runCurrent()
        assertNull(vm.branchBefore(0))

        activeNow.value = emptyList()
        runCurrent()
        assertNull(vm.branchBefore(1))
        assertNull(vm.branchBefore(-1))

        assertTrue(vm.send("A new sentence", ok))
        assertNull(vm.branchBefore(0))
    }
    /** Archive the on-screen conversation: switch to a new empty conversation, the original draft is kept and can be edited again after opening. */
    @Test fun archiveCurrentConversationStartsNewOneAndKeepsDraft() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        val vm = vm(store)
        vm.openConversation("a")
        vm.input("Unsent addition")
        runCurrent()

        assertTrue(vm.archiveConversation("a"))

        assertTrue(vm.ui.value.conversationId != "a")
        assertNotNull(store.archivedAt("a"))
        assertTrue(store.list().none { it.id == "a" })
        vm.openConversation("a")
        assertEquals("Unsent addition", vm.ui.value.input)
    }

    /** Archiving another conversation does not touch the current one, it only moves it out of the list. */
    @Test fun archiveOtherConversationKeepsCurrentAndHidesIt() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        store.append("b", Turn("Book a ticket", "Done", "succeeded"))
        val vm = vm(store)
        vm.openConversation("a")

        assertTrue(vm.archiveConversation("b"))

        assertEquals("a", vm.ui.value.conversationId)
        assertNotNull(store.archivedAt("b"))
        assertEquals(listOf("a"), store.list().map { it.id })
    }

    /** A conversation with a running or queued task is not archived. */
    @Test fun archiveRunningConversationIsRefused() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        val running = MutableStateFlow(listOf("a"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = running).also { runCurrent() }

        assertFalse(vm.archiveConversation("a"))
        assertNull(store.archivedAt("a"))
    }

    /** After cancelling archive it returns to the list, and the original pin is still there. */
    @Test fun unarchiveConversationBringsItBack() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        val vm = vm(store)
        vm.setPinned("a", true)
        assertTrue(vm.archiveConversation("a"))

        vm.unarchiveConversation("a")

        assertNull(store.archivedAt("a"))
        assertEquals(listOf("a"), store.list().map { it.id })
        assertNotNull(store.pinnedAt("a"))
    }

    /** Multi-select restore in the archive view: the selected ones return to the list, the rest stay archived. */
    @Test fun unarchiveConversationsRestoresSelectedOnes() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        store.append("b", Turn("Book a ticket", "Done", "succeeded"))
        store.append("c", Turn("Bookkeeping", "Recorded", "succeeded"))
        val vm = vm(store)
        listOf("a", "b", "c").forEach { assertTrue(store.setArchived(it, true)) }

        vm.unarchiveConversations(listOf("a", "c"))

        assertNull(store.archivedAt("a"))
        assertNull(store.archivedAt("c"))
        assertNotNull(store.archivedAt("b"))
        assertEquals(setOf("a", "c"), store.list().map { it.id }.toSet())
    }

    /** Normal drawer multi-select archive: running ones and the one currently being viewed are skipped, the rest are put away; returns how many were actually archived. */
    @Test fun archiveConversationsSkipsRunningAndCurrentOnes() = runTest {
        val store = ConversationStore(tmp.newFolder())
        listOf("a", "b", "c", "d").forEach { store.append(it, Turn("Number $it", "OK", "succeeded")) }
        val running = MutableStateFlow(listOf("c"))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, activeConversations = running).also { runCurrent() }
        vm.openConversation("a")

        assertEquals(2, vm.archiveConversations(listOf("a", "b", "c", "d")))

        assertEquals("a", vm.ui.value.conversationId)
        assertNull(store.archivedAt("a"))
        assertNotNull(store.archivedAt("b"))
        assertNull(store.archivedAt("c"))
        assertNotNull(store.archivedAt("d"))
    }

    @Test fun batchArchiveSkipsUnsentDraftButArchivesSavedConversationWithDraft() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("saved", Turn("Existing message", "Answer", "succeeded"))
        val vm = vm(store)
        vm.input("Not yet sent")
        val unsent = vm.ui.value.conversationId!!
        vm.openConversation("saved")
        vm.input("Draft of the existing conversation")
        vm.newConversation()
        runCurrent()

        assertTrue(vm.withDrafts(store.list()).any { it.id == unsent })
        assertEquals(1, vm.archiveConversations(listOf(unsent, "saved")))
        assertNull(store.archivedAt(unsent))
        assertNotNull(store.archivedAt("saved"))
        vm.openConversation(unsent)
        assertEquals("Not yet sent", vm.ui.value.input)
        vm.openConversation("saved")
        assertEquals("Draft of the existing conversation", vm.ui.value.input)
    }

    @Test fun personalTaskCanBeOpenedWhileOrdinaryConversationIsBusyWithoutStartingWork() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("personal-work", Turn("Organize the materials", "Organizing complete", "succeeded"))
        val vm = vm(store)
        vm.send("Doing the original thing", ok)
        emit(TaskState.Running(1, "Processing"))
        val originalId = vm.ui.value.conversationId
        vm.openConversation("personal-work")
        assertEquals(originalId, vm.ui.value.conversationId)
        vm.openPersonalTask("personal-work")
        assertEquals("personal-work", vm.ui.value.conversationId)
        assertEquals("Organize the materials", vm.ui.value.exchanges.first().goal)
        assertEquals(1, calls.count { it.startsWith("start:") })
    }

    @Test fun projectDraftPersistsOnSendAndDeletesWithProject() = runTest {
        val conversations = ConversationStore(tmp.newFolder("chats"))
        val projects = com.ganguydhrubo.aira.chat.ProjectStore(tmp.newFolder("projects"))
        val resolver = com.ganguydhrubo.aira.chat.WorkspaceResolver(conversations, projects)
        val p1 = projects.create("Research").getOrThrow()
        var deletedProjectId: String? = null
        val vm = ChatViewModel(
            backgroundScope, state, stage, actions, conversations,
            appLabel = { it }, activities = acts, steers = steerFlow,
            projectStore = projects,
            removeProject = { pid -> deletedProjectId = pid },
            workspaceResolver = resolver,
        ).also { runCurrent() }

        vm.newConversation(p1.id)
        assertEquals(p1.id, vm.ui.value.projectId)
        vm.input("Create a draft first")
        val draftId = vm.ui.value.conversationId!!
        assertEquals(com.ganguydhrubo.aira.cap.sandbox.WorkspaceKey.Project(p1.id), resolver.resolve(draftId))
        assertTrue(vm.send("Create a draft first", ok))
        assertEquals(p1.id, conversations.projectId(draftId))

        vm.deleteProject(p1.id)
        runCurrent()
        assertEquals(p1.id, deletedProjectId)
        assertNull(vm.ui.value.conversationId)
        assertNull(vm.ui.value.projectId)
    }

    @Test fun choosingMainModelWaitsForFirstMessageBeforeWritingSidecar() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val choice = ModelChoice.Model("cfg-2")
        val catalog = FakeMainModelCatalog(global = "m1", options = listOf(MainModelOption(choice, "m2")),
            labels = mapOf(choice to "m2"), allowed = setOf(choice))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, mainModels = catalog).also { runCurrent() }

        vm.chooseMainModel(choice)
        assertNull(vm.ui.value.conversationId)
        assertEquals(choice, vm.ui.value.mainModel.override)
        assertEquals("m2", vm.ui.value.mainModel.label)
        assertFalse(vm.ui.value.mainModel.fallback)
        assertTrue(tmp.root.listFiles().orEmpty().none { it.name.endsWith(".settings.json") })

        assertTrue(vm.send("Use the new model", ok))
        val id = vm.ui.value.conversationId!!
        assertEquals(choice, store.settings(id).main)
        vm.chooseMainModel(null)
        assertNull(store.settings(id).main)
        assertNull(vm.ui.value.mainModel.override)
        assertEquals("m1", vm.ui.value.mainModel.label)
    }

    @Test fun assignedButUnmaterializedConversationDoesNotGetEarlySidecar() = runTest {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        val choice = ModelChoice.Group("group-2")
        val catalog = FakeMainModelCatalog(global = "m1", options = listOf(MainModelOption(choice, "Group", group = true)),
            labels = mapOf(choice to "Group"), allowed = setOf(choice))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store,
            parallelFlag = { true }, mainModels = catalog).also { runCurrent() }
        vm.newConversation()
        val id = vm.ui.value.conversationId!!
        assertFalse(store.exists(id))

        vm.chooseMainModel(choice)
        assertFalse(java.io.File(dir, "$id.settings.json").exists())
        assertTrue(vm.send("First sentence", ok))
        assertEquals(choice, store.settings(id).main)
    }

    @Test fun unavailableChoiceIsRetainedWhileChipShowsGlobalFallback() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val id = store.newConversation()
        store.append(id, Turn("One", "A", "succeeded"))
        val gone = ModelChoice.Model("gone")
        store.setSettings(id, com.ganguydhrubo.aira.chat.ConversationSettings(gone))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store,
            mainModels = FakeMainModelCatalog(global = "m1")).also { runCurrent() }

        vm.openConversation(id)
        runCurrent()
        assertTrue(vm.ui.value.mainModel.fallback)
        assertEquals("m1", vm.ui.value.mainModel.label)
        assertEquals(gone, vm.ui.value.mainModel.override)
        assertEquals(gone, store.settings(id).main)
    }

    @Test fun catalogChangesRefreshChipWithoutChangingStoredChoice() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val catalog = FakeMainModelCatalog(global = "m1")
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, mainModels = catalog).also { runCurrent() }
        assertEquals("m1", vm.ui.value.mainModel.label)

        catalog.global = "m3"
        catalog.changes.emit(Unit)
        runCurrent()
        assertEquals("m3", vm.ui.value.mainModel.label)
        assertNull(vm.ui.value.mainModel.override)
    }

    @Test fun switchingConversationsDoesNotCarryPendingChoice() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val choice = ModelChoice.Model("cfg-2")
        val catalog = FakeMainModelCatalog(global = "m1", labels = mapOf(choice to "m2"), allowed = setOf(choice))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, mainModels = catalog).also { runCurrent() }
        vm.chooseMainModel(choice)
        vm.newConversation()
        assertNull(vm.ui.value.mainModel.override)
        assertEquals("m1", vm.ui.value.mainModel.label)
        assertTrue(vm.send("Follow global", ok))
        assertNull(store.settings(vm.ui.value.conversationId!!).main)
    }

    @Test fun abandonedUnnumberedChoiceDoesNotReturnAfterOpeningExistingAndStartingNew() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val existing = store.newConversation()
        store.append(existing, Turn("Existing", "Answer", "succeeded"))
        val choice = ModelChoice.Model("cfg-2")
        val catalog = FakeMainModelCatalog(global = "m1", labels = mapOf(choice to "m2"), allowed = setOf(choice))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store, mainModels = catalog).also { runCurrent() }

        vm.chooseMainModel(choice)
        vm.openConversation(existing)
        vm.newConversation()

        assertNull(vm.ui.value.conversationId)
        assertNull(vm.ui.value.mainModel.override)
        assertEquals("m1", vm.ui.value.mainModel.label)
        assertTrue(vm.send("Follow global", ok))
        assertNull(store.settings(vm.ui.value.conversationId!!).main)
    }

    @Test fun assignedDraftChoiceDoesNotLeakIntoAnotherConversation() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val existing = store.newConversation()
        store.append(existing, Turn("Existing", "Answer", "succeeded"))
        val choice = ModelChoice.Model("cfg-2")
        val catalog = FakeMainModelCatalog(global = "m1", labels = mapOf(choice to "m2"), allowed = setOf(choice))
        val vm = ChatViewModel(backgroundScope, state, stage, actions, store,
            parallelFlag = { true }, mainModels = catalog).also { runCurrent() }

        vm.chooseMainModel(choice)
        val draft = vm.claimConversation()
        vm.openConversation(existing)
        assertTrue(vm.send("Leave the old conversation alone", ok))

        assertNull(store.settings(existing).main)
        assertFalse(java.io.File(tmp.root, "$draft.settings.json").exists())
    }
}

private class FakeMainModelCatalog(
    var global: String? = null,
    private val options: List<MainModelOption> = emptyList(),
    private val labels: Map<ModelChoice, String> = emptyMap(),
    private val allowed: Set<ModelChoice> = emptySet(),
) : MainModelCatalog {
    override val changes = MutableSharedFlow<Unit>()
    override fun options(): List<MainModelOption> = options
    override fun usable(choice: ModelChoice?): ModelChoice? = choice?.takeIf { it in allowed }
    override fun label(choice: ModelChoice): String? = labels[choice]
    override fun globalLabel(): String? = global
    override fun isGroup(choice: ModelChoice): Boolean = choice is ModelChoice.Group
}
