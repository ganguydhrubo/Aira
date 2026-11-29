package com.ganguydhrubo.aira.task

import android.os.IBinder
import android.util.DisplayMetrics
import com.ganguydhrubo.aira.browser.PageLoans
import com.ganguydhrubo.aira.cap.phone.a11y.LazyPhoneScreen
import com.ganguydhrubo.aira.cap.web.WebStack
import com.ganguydhrubo.aira.cap.web.WebTab
import com.ganguydhrubo.aira.core.device.access.AppAccessDenied
import com.ganguydhrubo.aira.core.agent.SpeedFlags
import com.ganguydhrubo.aira.core.cap.phone.AppPacePlan
import com.ganguydhrubo.aira.core.model.decision.DecisionModel
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.learn.memory.MemoryStore
import com.ganguydhrubo.aira.core.learn.memory.ProfileEntry
import com.ganguydhrubo.aira.core.learn.memory.TaskMemoryStore
import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.run.ResourceScope
import com.ganguydhrubo.aira.core.run.trace.RunTrace
import com.ganguydhrubo.aira.core.model.usage.RunUsageTally
import com.ganguydhrubo.aira.core.model.usage.DeepSeekRunCost
import com.ganguydhrubo.aira.core.run.RunSpec
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.screen.user.UserScreenSource
import com.ganguydhrubo.aira.record.DetailedTraces
import com.ganguydhrubo.aira.record.RunHandle
import com.ganguydhrubo.aira.record.RunStore
import com.ganguydhrubo.aira.settings.RunApproval
import com.ganguydhrubo.aira.settings.MemorySwitches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * State shared by the stages of one run assembly that must be released at the end.
 * Each stage ([assembleModels], [assemblePhone]...) records what it built here; it does not go through "build then record in a variable", so a cancel landing in the middle cannot leak anything.
 */
internal class RunAssembly(
    val traces: DetailedTraces,
    // One reported token budget is shared by the whole run; subtasks reuse the one in the coroutine context and do not open a separate allowance.
    val tokenBudget: Long?,
    showCost: Boolean,
    // Ask / autonomous: take one at the start; it follows when the switch in developer options changes; hand it back at the end
    val approvalControl: com.ganguydhrubo.aira.settings.ApprovalControl,
    // Side coroutines during the task (helper connection state, mute and move-away watching, state publishing); cancelled together when the task ends
    val side: CoroutineScope,
) {
    // Virtual screen, web display and so on: owned by this the moment they are built, and released together at the end
    val resources = ResourceScope()
    val traceTicket = traces.ticket()
    // Model requests metered in this run (including side calls), recorded into the run record at the end
    val tally = RunUsageTally(tokenBudget, if (showCost) DeepSeekRunCost() else null)
    // The phone side (built-in helper, accessibility, virtual screen) is only connected at the first launch_app: tasks that use only the web or the sandbox do not need them
    var connection: com.ganguydhrubo.aira.cap.phone.shell.ShellBinding? = null
    var smsLogin: com.ganguydhrubo.aira.cap.phone.sms.AndroidSmsLogin? = null
    var watcher: DeviceStateWatcher? = null
    var mute: AudioMute? = null
    // What the model marked for each app when the task ends, keep or close (on the phone port); handed to the built-in helper at the end
    var afterTask: com.ganguydhrubo.aira.core.screen.uistate.AfterTaskMarks? = null
    var shellDeath: IBinder.DeathRecipient? = null
    var shellBinder: IBinder? = null
    var record: RunHandle? = null
    var runStore: RunStore? = null
    // Built only when a URL is first opened; if never built, there is nothing to close
    var webStack: WebStack? = null
    // The current surface (phone/web) depends on the dispatcher; the picture-in-picture source switches with it
    var dispatcher: ToolDispatcher? = null
    var mcpEvents: AutoCloseable? = null
    var liveFeed: AutoCloseable? = null
    var approval: RunApproval? = null
    // App access boundary: shared by the tools and the preview (built when the phone port is connected); when the window has not changed the check result is reused, so the preview does not ask about the window on every frame
    var accessGuard: com.ganguydhrubo.aira.core.screen.uistate.AppAccessScreenPort? = null
    var smsPrivacy: com.ganguydhrubo.aira.core.cap.phone.sms.SmsPrivateScreen? = null

    suspend fun previewAllowed(): Boolean {
        if (smsPrivacy?.imagesPrivate == true) return false
        val guard = accessGuard ?: return false
        return try {
            guard.checkAppAccess()
            true
        } catch (e: CancellationException) { throw e }
        catch (_: AppAccessDenied) { false }
    }
}

internal class RunModels(
    val model: ChatModel,
    // The user asked about a page in the browser: that page is lent to this task as its current web tab
    val pageLoan: PageLoans.Loan<WebTab>?,
    val light: ChatModel?,
    val decision: DecisionModel?,
    val routedLight: ChatModel?,
    val vision: ChatModel?,
    val visionFallbacks: List<ChatModel>,
    val lightFallbacks: List<ChatModel>,
    val mainFallbacks: List<ChatModel>,
    val mainProviderIds: List<String?>,
    val knowledge: KnowledgeStore,
    val skills: GuideCatalog,
)

internal class RunPhone(
    val appAccess: com.ganguydhrubo.aira.settings.AppAccessStore,
    val metrics: DisplayMetrics,
    val pace: AppPacePlan,
    val shellUp: MutableStateFlow<Boolean>,
    val states: DeviceStateWatcher,
    val phoneScreen: LazyPhoneScreen,
    val accessedPhone: com.ganguydhrubo.aira.core.screen.uistate.AppAccessScreenPort,
    val privatePhone: com.ganguydhrubo.aira.core.cap.phone.sms.SmsPrivateScreen,
)

internal class RunRecord(val sink: RunSink, val trace: RunTrace?)

internal class RunMemory(
    val apps: List<Pair<String, String>>,
    val speed: SpeedFlags,
    val switches: MemorySwitches,
    val memory: MemoryStore?,
    val taskMemory: TaskMemoryStore?,
    val profileSnapshot: List<ProfileEntry>,
    val utterances: UserUtterances,
    val catalog: GuideCatalog,
)

internal class RunPrompt(val userScreens: UserScreenSource, val basePrompt: String, val personaLabel: String?, val runSpec: RunSpec)

internal class RunTools(val runApproval: RunApproval, val promptHook: com.ganguydhrubo.aira.plugin.PluginPromptHook, val tools: ToolDispatcher)
