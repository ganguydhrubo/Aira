package com.ganguydhrubo.aira.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.chat.DeleteImpact
import com.ganguydhrubo.aira.chat.ProjectDeleteImpact
import com.ganguydhrubo.aira.chat.ProjectStore
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.settings.RecommendedTaskStore
import com.ganguydhrubo.aira.takeover.Takeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import com.ganguydhrubo.aira.chat.ui.ChatScreen
import com.ganguydhrubo.aira.chat.ui.ChatViewModel
import com.ganguydhrubo.aira.chat.ui.ChatWithDrawer
import com.ganguydhrubo.aira.chat.ui.TaskActions

/**
 * Drawer project grouping UI test: create a project and start a conversation in it, the project pill at the top of the chat page,
 * collapse/expand a project, rename a project, and when deleting a project clean up its member conversations while keeping standalone conversations.
 */
@RunWith(AndroidJUnit4::class)
class ProjectDrawerUiTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "project-drawer-chat-" + UUID.randomUUID()))
    private val projects = ProjectStore(File(context.cacheDir, "project-drawer-proj-" + UUID.randomUUID()))
    private val recommendations = RecommendedTaskStore(File(context.cacheDir, "recommendations-" + UUID.randomUUID())).also {
        it.ensureLoaded { emptyList() }
    }
    private val removedProjects = mutableListOf<String>()

    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) {}
        override fun cancel() {}
        override fun resume() {}
        override fun takeOver() {}
        override fun handBack() {}
        override fun finishedMyself() {}
        override fun skip() {}
        override fun answer(text: String) {}
        override fun approve(key: Int) {}
        override fun decline(key: Int) {}
    }

    private fun vm(
        projectImpact: ProjectDeleteImpact = ProjectDeleteImpact(conversations = 0, runningTasks = 0, schedules = 0),
        parallel: Boolean = false,
    ) = ChatViewModel(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        MutableStateFlow(TaskState.Idle),
        MutableStateFlow(Takeover.Stage.None),
        actions,
        store,
        deletionImpact = { DeleteImpact(runningTask = false, schedules = 0) },
        removeConversation = { store.delete(it) },
        branchTitle = { "$it · branch" },
        parallelFlag = { parallel },
        sandboxReady = MutableStateFlow(false),
        io = Dispatchers.Main.immediate,
        projectStore = projects,
        projectDeletionImpact = { projectImpact },
        removeProject = { id ->
            removedProjects += id
            store.list(includeArchived = true).filter { it.projectId == id }.forEach { store.delete(it.id) }
            projects.delete(id)
        },
    )

    private fun show(vm: ChatViewModel, drawerOpen: Boolean) {
        compose.setContent {
            ChatWithDrawer(
                vm, Prerequisites.Check(emptyList()), reduceMotion = true,
                conversations = { store.list(includeArchived = true) }, conversationChanges = store.changes, conversationTitle = store::title,
                onSettings = {}, reopen = drawerOpen,
            ) { open ->
                ChatScreen(
                    vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false),
                    reduceMotion = true, onOpenDrawer = open, openSettings = {}, recommendations = recommendations,
                )
            }
        }
        compose.waitForIdle()
    }

    @Test fun createProjectShowsPillAndSupportsQuickNewChatFromHeader() {
        val vm = vm(parallel = true)
        show(vm, drawerOpen = true)

        compose.onNodeWithTag("drawer-new-project").performClick()
        compose.onNodeWithTag("project-name-field").performTextReplacement("Aira Engineering")
        compose.onNodeWithTag("confirm-create-project").performClick()
        compose.waitForIdle()

        val created = projects.projects.value.single()
        assertEquals("Aira Engineering", created.name)
        assertEquals(created.id, vm.ui.value.projectId)
        compose.onNode(hasText("Aira Engineering") and hasAnyAncestor(hasTestTag("chat-project-pill"))).assertIsDisplayed()

        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNode(hasTestTag("project-header") and hasText("Aira Engineering")).assertExists()
        compose.onNode(hasTestTag("project-new-chat") and hasAnyAncestor(hasTestTag("drawer"))).performClick()
        compose.waitForIdle()

        assertEquals(created.id, vm.ui.value.projectId)
        compose.onNode(hasText("Aira Engineering") and hasAnyAncestor(hasTestTag("chat-project-pill"))).assertIsDisplayed()
    }

    @Test fun collapseRenameAndDeleteProjectRemoveMembersOnly() {
        val existing = projects.create("Client app").getOrThrow()
        store.append("c1", Turn("Architecture discussion", "OK", "succeeded"))
        store.setTitle("c1", "Architecture discussion")
        store.setProject("c1", existing.id)
        store.append("c2", Turn("Member chat", "OK", "succeeded"))
        store.setTitle("c2", "Member chat")
        store.setProject("c2", existing.id)
        store.append("c3", Turn("Standalone chat", "OK", "succeeded"))
        store.setTitle("c3", "Standalone chat")

        val vm = vm(projectImpact = ProjectDeleteImpact(conversations = 2, runningTasks = 1, schedules = 2))
        show(vm, drawerOpen = true)

        // Collapsing/expanding a project hides and re-shows its member conversations
        compose.onNode(hasTestTag("conversation-row") and hasText("Member chat")).assertExists()
        compose.onNode(hasTestTag("project-header") and hasText("Client app")).performClick()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Member chat").fetchSemanticsNodes().size)
        compose.onNode(hasTestTag("project-header") and hasText("Client app")).performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("conversation-row") and hasText("Member chat")).assertExists()

        // Long-press the project header to rename it to "On-device core"
        compose.onNode(hasTestTag("project-header") and hasText("Client app")).performTouchInput { longClick() }
        compose.onNodeWithTag("project-menu-rename").performClick()
        compose.onNodeWithTag("project-name-field").performTextReplacement("On-device core")
        compose.onNodeWithTag("confirm-rename-project").performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("project-header") and hasText("On-device core")).assertExists()

        // Long-press the project header to delete the project: the confirm dialog states the impact and keeps the original conversations
        compose.onNode(hasTestTag("project-header") and hasText("On-device core")).performTouchInput { longClick() }
        compose.onNodeWithTag("project-menu-delete").performClick()
        compose.onNodeWithTag("delete-project-body").assertExists()
        val body = compose.onNodeWithTag("delete-project-body").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()
        assertTrue(body, "On-device core" in body && "stopped" in body && "2" in body)

        compose.onNodeWithTag("confirm-delete-project").performClick()
        compose.waitUntil(5_000) { existing.id in removedProjects }
        compose.waitForIdle()

        assertEquals(0, compose.onAllNodesWithText("On-device core").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Architecture discussion").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Member chat").fetchSemanticsNodes().size)
        compose.onNode(hasTestTag("conversation-row") and hasText("Standalone chat")).assertExists()
    }

    @Test fun archivedListShowsProjectNameForProjectChats() {
        val project = projects.create("Research project").getOrThrow()
        store.append("c-arch", Turn("Archive member chat", "OK", "succeeded"))
        store.setTitle("c-arch", "Archive member chat")
        store.setProject("c-arch", project.id)
        store.setArchived("c-arch", true)
        store.append("c-solo", Turn("Archive standalone chat", "OK", "succeeded"))
        store.setTitle("c-solo", "Archive standalone chat")
        store.setArchived("c-solo", true)

        val vm = vm()
        show(vm, drawerOpen = true)

        compose.onNodeWithTag("drawer-archive").performClick()
        compose.waitForIdle()

        compose.onNode(hasTestTag("conversation-row") and hasText("Archive member chat") and hasText("Research project")).assertExists()
        compose.onNode(hasTestTag("conversation-row") and hasText("Archive standalone chat")).assertExists()
    }
}
