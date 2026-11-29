package com.ganguydhrubo.aira.settings.ui

import com.ganguydhrubo.aira.core.device.shell.HelperRestart
import com.ganguydhrubo.aira.EnglishUi
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.capsule.CapsuleMode
import com.ganguydhrubo.aira.core.agent.SpeedFlags
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxStatus
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.core.device.shell.ShellTransport
import com.ganguydhrubo.aira.core.device.shell.ShizukuPlatformState
import com.ganguydhrubo.aira.settings.AccessibilityState
import com.ganguydhrubo.aira.settings.Problem
import com.ganguydhrubo.aira.settings.SystemStatus
import com.ganguydhrubo.aira.settings.WebSearchConfig
import com.ganguydhrubo.aira.task.ParallelCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.Modifier
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.core.cap.phone.OperatingPace
import com.ganguydhrubo.aira.capsule.ui.CapsuleScreen
import com.ganguydhrubo.aira.ui.awaitOne
import com.ganguydhrubo.aira.ui.clickInDialog

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val ready = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)

    private fun home(
        status: SystemStatus = ready,
        mainModel: String? = "DeepSeek",
        onProblem: (Problem) -> Unit = {},
        opened: MutableList<String> = mutableListOf(),
    ) {
        compose.setContent {
            SettingsContent(
                status = status, androidRelease = "14", mainModel = mainModel, onBack = {}, onProblem = onProblem,
                onOpenModels = { opened += "models" }, onOpenPhoneOps = { opened += "phone" }, onOpenDuringWork = { opened += "work" },
                onOpenProactive = { opened += "proactive" },
                capsuleMode = CapsuleMode.DuringTasks, onOpenCapsule = { opened += "capsule" }, onOpenNotifications = { opened += "notifications" },
                onOpenLanguage = { opened += "language" }, onOpenAppAccess = { opened += "access" },
                onOpenMemory = { opened += "memory" }, onOpenAdvanced = { opened += "advanced" },
                versionName = "0.1.0", onOpenAbout = { opened += "about" },
            )
        }
    }

    /** The page is one long scrolling column: scroll the row into the viewport first, then assert or click. */
    private fun scrollTo(text: String) {
        compose.awaitOne(text).performScrollTo()
        compose.waitForIdle()
    }

    @Test
    fun homeShowsGroupsStatusAndValues() {
        home()
        compose.onNodeWithText("All set").assertIsDisplayed()
        compose.onNodeWithText("Capabilities").assertIsDisplayed()
        // The home page only shows common status such as the model, phone control, notifications and version.
        for (v in listOf("DeepSeek", "Ready", "Normal", "0.1.0")) {
            scrollTo(v)
            compose.onNodeWithText(v).assertIsDisplayed()
        }
    }

    @Test
    fun homeOmitsStaticEntrySubtitles() {
        compose.setContent {
            SettingsContent(
                status = ready, androidRelease = "14", mainModel = "DeepSeek", onBack = {}, onProblem = {}, onOpenModels = {},
                onOpenCalls = {}, onOpenProactive = {}, onOpenAppAccess = {}, onOpenSmsLogin = {},
                onOpenDuringWork = {}, capsuleMode = CapsuleMode.Always, onOpenCapsule = {}, onOpenNotifications = {},
                onOpenMemory = {}, onOpenBackup = {}, onOpenRecommendations = {}, onOpenPersonas = {}, onOpenAdvanced = {},
                versionName = "0.1.0", onOpenAbout = {}, onPersonalStart = {}, autoArchiveDays = 7, onOpenAutoArchive = {},
            )
        }
        val staticCopy = listOf(
            "Model set up · Phone control ready",
            "Models, providers & Token usage",
            "Cellular calls with realtime voice",
            "Reads notifications from apps you choose",
            "Autonomous mode, pace, step limit & sound",
            "See task progress on screen while using other apps",
            "Choose how Aira speaks with you",
            "When they pop up, change in system settings",
            "Use Personal Assistant as your first screen",
            "Memories, skills, saved routes & website sign-ins",
            "Export everything to a ZIP file, or restore from one",
            "Chats without new messages for a while move to the archive",
            "Manage saved task titles and instructions",
            "Block apps and screen sharing per app",
            "Off by default · trusted local profiles",
            "Extensions, network, runtime & maintenance",
        )
        for (text in staticCopy) compose.onAllNodesWithText(text).assertCountEquals(0)
        for (value in listOf("DeepSeek", "Ready", "Normal", "7 days", "0.1.0")) {
            scrollTo(value)
            compose.onNodeWithText(value).assertIsDisplayed()
        }
    }

    @Test
    fun homeRowsOpenTheirPages() {
        val opened = mutableListOf<String>()
        home(opened = opened)
        // "Proactive" comes before "Task running"
        for (t in listOf("Model", "Phone control", "Proactive", "Task running", "Floating capsule", "Language & appearance", "Notifications", "Memory & data", "App access", "Advanced", "About Aira")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        assertEquals(listOf("models", "phone", "proactive", "work", "capsule", "language", "notifications", "memory", "access", "advanced", "about"), opened)
    }

    /** Advanced & other puts connections, maintenance and engineering entries together, and each row still opens its original sub-page. */
    @Test
    fun advancedRowsOpenTheirPages() {
        val opened = mutableListOf<String>()
        compose.setContent {
            AdvancedSettingsContent(
                onBack = {}, proxy = "", onOpenProxy = { opened += "proxy" },
                sandbox = SandboxStatus.Ready(network = false), onOpenSandbox = { opened += "sandbox" },
                onOpenRecovery = { opened += "recovery" },
                computerAccess = false, onOpenComputerAccess = { opened += "computer" },
                mcpServersCount = 0, onOpenMcpServers = { opened += "mcp" },
                showDeveloper = true, onOpenDeveloper = { opened += "dev" },
                onQuit = { opened += "quit" },
            )
        }
        for (t in listOf("Network proxy", "Files & computing environment", "Connect a computer", "MCP servers", "Recovery & repair")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        compose.onNodeWithText("Developer options").performScrollTo().performClick()
        scrollTo("Quit Aira completely")
        compose.onNodeWithText("Quit Aira completely").performClick()
        assertEquals(listOf("proxy", "sandbox", "computer", "mcp", "recovery", "dev", "quit"), opened)
    }

    /** There is no developer options row in "Advanced & other" in the release build. */
    @Test
    fun developerRowHiddenInRelease() {
        compose.setContent { AdvancedSettingsContent(onBack = {}, showDeveloper = false) }
        compose.onAllNodesWithText("Developer options").assertCountEquals(0)
    }

    /** When there is a problem the status card becomes a prompt, and the button hands the problem to onProblem. */
    @Test
    fun statusCardTurnsIntoFixPrompt() {
        val clicked = mutableListOf<Problem>()
        home(
            SystemStatus(34, BuiltinShellStatus.WirelessDebuggingOff, AccessibilityState.On, notificationsAllowed = true),
            onProblem = { clicked += it },
        )
        compose.onNodeWithText("Wireless debugging is off").assertIsDisplayed()
        compose.onAllNodesWithText("All set").assertCountEquals(0)
        compose.onNodeWithText("Needs attention").assertIsDisplayed()
        compose.awaitOne("Turn on").performClick()
        assertEquals(listOf<Problem>(Problem.PhoneHelper(BuiltinShellStatus.WirelessDebuggingOff)), clicked)
    }

    @Test
    fun noModelAndOldSystem() {
        home(SystemStatus(30, BuiltinShellStatus.Running, AccessibilityState.EnabledNotRunning, notificationsAllowed = false), mainModel = null)
        compose.onNodeWithText("Phone control unavailable").assertIsDisplayed()
        compose.onNodeWithText("Not set").assertIsDisplayed()
        compose.onNodeWithText("Not supported").assertIsDisplayed()
    }

    @Test
    fun phoneOpsPageShowsPermissionRowsAndPairing() {
        var repaired = 0
        compose.setContent {
            PhoneOpsScreen(
                SystemStatus(34, BuiltinShellStatus.WirelessDebuggingOff, AccessibilityState.On, notificationsAllowed = true),
                "14", onProblem = {}, onRepair = { repaired++ }, onUnpair = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Accessibility service").assertIsDisplayed()
        compose.onNodeWithText("On").assertIsDisplayed()
        compose.onNodeWithText("Wireless debugging off").assertIsDisplayed()
        compose.onNodeWithText("Android 14").assertIsDisplayed()
        compose.onNodeWithText(PhoneSetupCopy.usageNote(HelperRestart.None)).performScrollTo().assertExists()
        compose.onNodeWithText(PhoneSetupCopy.REPAIR).performScrollTo().performClick()
        assertEquals(1, repaired)
    }

    /** Notifications page: with the master switch allowed, one channel lowered and progress turned off, each row shows its status, and tapping each row hands off to onFix. */
    @Test
    fun notificationsPageShowsChannelsAndOpensThem() {
        val fixes = mutableListOf<Fix>()
        compose.setContent {
            NotificationsScreen(
                ready.copy(attentionImportance = 4, resultImportance = 2, progressImportance = 0), onFix = { fixes += it }, onBack = {},
            )
        }
        compose.onNodeWithText("Allowed").assertIsDisplayed()
        compose.onNodeWithText("When you need to take over, approve or answer").assertIsDisplayed()
        compose.onNodeWithText("Pops up").assertIsDisplayed()
        compose.onNodeWithText("Shade only").assertIsDisplayed()
        compose.onNodeWithText("Off").assertIsDisplayed()
        compose.onNodeWithText(StatusCopy.NOTIF_FOOTER).assertExists()
        compose.onNodeWithText("Live task updates").assertDoesNotExist()
        compose.onNodeWithText("Needs you").performClick()
        compose.onNodeWithText("Task result").performClick()
        compose.onNodeWithText("Task progress").performClick()
        assertEquals(listOf(Fix.OpenAttentionChannel, Fix.OpenResultChannel, Fix.OpenProgressChannel), fixes)
    }

    @Test
    fun notificationsPageOpensLiveUpdatesOnAndroid16() {
        val fixes = mutableListOf<Fix>()
        compose.setContent { NotificationsScreen(ready.copy(sdkInt = 36), onFix = { fixes += it }, onBack = {}) }
        compose.onNodeWithText("Live task updates").performScrollTo().performClick()
        assertEquals(listOf(Fix.OpenLiveTaskSettings), fixes)
    }

    /** Master switch off: gives "Turn on", and all three channels show Off. */
    @Test
    fun notificationsPageWhenAppOff() {
        val fixes = mutableListOf<Fix>()
        compose.setContent { NotificationsScreen(ready.copy(notificationsAllowed = false), onFix = { fixes += it }, onBack = {}) }
        compose.onAllNodesWithText("Off").assertCountEquals(3)
        compose.onNodeWithText("Turn on").performClick()
        assertEquals(listOf(Fix.AllowNotifications), fixes)
    }

    @Test
    fun unpairAsksFirst() {
        var unpaired = 0
        compose.setContent { PhoneOpsScreen(ready, "14", onProblem = {}, onRepair = {}, onUnpair = { unpaired++ }, onBack = {}) }
        compose.onNodeWithText(PhoneSetupCopy.UNPAIR).performScrollTo().performClick()
        assertEquals(0, unpaired)
        compose.clickInDialog(PhoneSetupCopy.UNPAIR_CONFIRM)
        assertEquals(1, unpaired)
    }

    /** When the parallel switch is on but the device does not support it: the row is greyed out, says why, and has no plus or minus. */
    @Test
    fun parallelDisabledShowsReason() {
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = ParallelSetting(2, ParallelCapability.detect(33, lowRam = false, userMax = 2, secondDisplayFailed = false)),
                onParallelMax = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Tasks at once").assertIsDisplayed()
        compose.onNodeWithText("Running several tasks at once needs Android 14 or later").assertIsDisplayed()
        compose.onNodeWithText("1").assertIsDisplayed()
        compose.onNodeWithText("+").assertDoesNotExist()
    }

    @Test
    fun parallelMaxAdjustable() {
        val picked = mutableListOf<Int>()
        var max by mutableStateOf(2)
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = ParallelSetting(max, ParallelCapability.detect(34, lowRam = false, userMax = max, secondDisplayFailed = false)),
                onParallelMax = { max = it; picked += it }, onBack = {},
            )
        }
        compose.onNodeWithText("Keep screen on").assertIsDisplayed()
        compose.onNodeWithText("2").assertIsDisplayed()
        compose.onNodeWithText("+").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("3").assertIsDisplayed()
        compose.onNodeWithText("−").performClick()
        assertEquals(listOf(3, 2), picked)
    }

    @Test
    fun duringWorkWithoutParallelHasNoParallelRow() {
        compose.setContent {
            DuringWorkScreen(true, {}, true, {}, parallel = null, onParallelMax = {}, onBack = {})
        }
        compose.onNodeWithText("Mute the app being used").assertIsDisplayed()
        compose.onAllNodesWithText("Tasks at once").assertCountEquals(0)
    }

    /** The two "While working" items are on by default and the user can turn them off: tapping the switch calls back with the new value. */
    @Test
    fun duringWorkTogglesCanBeTurnedOff() {
        val changes = mutableListOf<String>()
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = { changes += "screen:$it" },
                muteTarget = true, onMuteTarget = { changes += "mute:$it" },
                parallel = null, onParallelMax = {}, onBack = {},
            )
        }
        compose.onNodeWithTag("work-keep-screen-on").performClick()
        compose.onNodeWithTag("work-mute-target").performClick()
        assertEquals(listOf("screen:false", "mute:false"), changes)
    }

    /** While working > Operating pace: Fast, Standard (default) and Human-like, pick one of three, tapping calls back with the new value. */
    @Test
    fun operatingPaceIsOneChoiceOfThree() {
        val picked = mutableListOf<OperatingPace>()
        compose.setContent {
            DuringWorkScreen(true, {}, true, {}, parallel = null, onParallelMax = {}, onBack = {}, onOperatingPace = { picked += it })
        }
        compose.onNodeWithText("Operating pace").assertIsDisplayed()
        compose.onNodeWithText("Fast").assertIsDisplayed()
        compose.onNodeWithText("Standard (default)").assertIsDisplayed()
        compose.onNodeWithText("Human-like").performClick()
        compose.onNodeWithText("Fast").performClick()
        assertEquals(listOf(OperatingPace.HUMAN, OperatingPace.FAST), picked)
    }

    /** The "Floating capsule" row on the home page shows the current choice. */
    @Test
    fun capsuleRowShowsCurrentChoice() {
        compose.setContent {
            SettingsContent(status = ready, androidRelease = "14", mainModel = "m", onBack = {}, onProblem = {}, onOpenModels = {}, capsuleMode = CapsuleMode.Always)
        }
        compose.awaitOne("Always").assertIsDisplayed()
    }

    /** The floating capsule sub-page offers a choice of three, picking calls back with the new value; the footer note refers to the accessibility service. */
    @Test
    fun capsulePageOffersThreeChoices() {
        var mode by mutableStateOf(CapsuleMode.DuringTasks)
        val picked = mutableListOf<CapsuleMode>()
        compose.setContent { CapsuleScreen(mode, onMode = { picked += it; mode = it }, onBack = {}) }
        compose.awaitOne("During tasks").assertIsDisplayed()
        compose.onNodeWithText("Off").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Auto-hide at screen edge").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Hide capsule in fullscreen").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Available in Quick Settings").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("How visible it is after a few idle seconds", substring = true).assertDoesNotExist()
        compose.onNodeWithText("The foreground app fills the screen", substring = true).assertDoesNotExist()
        // The footnote is under the three options, so on a short screen or with a large font you need to scroll to see it
        compose.onNodeWithText("Accessibility service", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Always").performScrollTo().performClick()
        compose.onNodeWithText("Off").performScrollTo().performClick()
        assertEquals(listOf(CapsuleMode.Always, CapsuleMode.Off), picked)
    }

    /** "Clear all" asks first; after confirming it clears, the count becomes 0 and the button disappears; cancelling changes nothing. */
    @Test
    fun clearRoutesAsksThenEmpties() {
        var routes by mutableStateOf(3)
        var cleared = 0
        compose.setContent { RoutesScreen(routes, onClear = { cleared++; routes = 0 }, onBack = {}) }
        compose.onNodeWithText("Saved routes").assertIsDisplayed()
        compose.onNodeWithText("3 routes", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Clear all").performClick()
        compose.clickInDialog("Cancel")
        assertEquals(0, cleared)
        compose.onNodeWithText("Clear all").performClick()
        compose.awaitOne("Clear all saved routes?", inDialog = true).assertIsDisplayed()
        compose.clickInDialog("Clear")
        assertEquals(1, cleared)
        compose.onNodeWithText("0 routes", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Clear all").assertDoesNotExist()
    }

    /** Developer options: eight switches in two groups, Speed and Experiments, and one tap opens that item. */
    @Test
    fun developerOptionsHasTwoGroupsAndToggles() {
        val changed = mutableListOf<SpeedFlags>()
        var flags by mutableStateOf(SpeedFlags.OFF)
        compose.setContent { DeveloperOptionsScreen(flags, onSpeed = { flags = it; changed += it }, onBack = {}) }
        compose.onNodeWithText("Speed").assertIsDisplayed()
        for (t in listOf("Read elements first, images when needed", "Return screen changes after actions", "Do several steps when sure", "Open the target page directly", "Easy steps go to the light model")) {
            scrollTo(t)
            compose.onNodeWithText(t).assertIsDisplayed()
        }
        scrollTo("Experiments")
        compose.onNodeWithText("Experiments").assertIsDisplayed()
        scrollTo("Repeat what worked last time")
        compose.onNodeWithText("Repeat what worked last time").performClick()
        assertEquals(listOf(SpeedFlags(replay = true)), changed)
        scrollTo("Run chats in parallel")
        scrollTo("Structured summaries for long tasks")
        compose.onNodeWithText("Structured summaries for long tasks").assertIsDisplayed()
    }

    @Test
    fun deviceFilesExperimentalSwitchToggles() {
        val toggled = mutableListOf<Boolean>()
        var enabled by mutableStateOf(false)
        compose.setContent {
            DeveloperOptionsScreen(SpeedFlags.OFF, onSpeed = {}, onBack = {}, deviceFiles = enabled,
                onDeviceFiles = { enabled = it; toggled += it })
        }
        scrollTo("Import device files")
        compose.onNodeWithTag("dev-device-files").assertIsOff().performClick()
        compose.onNodeWithTag("dev-device-files").assertIsOn()
        compose.onNodeWithText("Import device files").performClick()
        compose.onNodeWithTag("dev-device-files").assertIsOff()
        assertEquals(listOf(true, false), toggled)
    }

    /** "Autonomous mode" is first in task running, off by default; tapping the switch or the whole row both toggle it. */
    @Test
    fun autonomousSwitchComesFirstAndToggles() {
        val toggled = mutableListOf<Boolean>()
        var on by mutableStateOf(false)
        compose.setContent {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = null, onParallelMax = {}, onBack = {}, autonomous = on, onAutonomous = { toggled += it; on = it },
            )
        }
        compose.onNodeWithText(AutonomyCopy.GROUP).assertIsDisplayed()
        compose.onNodeWithText(AutonomyCopy.TITLE).assertIsDisplayed()
        compose.onNodeWithTag("work-autonomous").assertIsOff().performClick()
        compose.onNodeWithTag("work-autonomous").assertIsOn()
        compose.onNodeWithText(AutonomyCopy.TITLE).performClick()
        compose.onNodeWithTag("work-autonomous").assertIsOff()
        assertEquals(listOf(true, false), toggled)
    }

    /** "Visual positioning verified" moved to developer options: it appears only when there is a vision model, and tapping toggles it. */
    @Test
    fun groundingSwitchShowsOnlyWithVisionModel() {
        val toggled = mutableListOf<Boolean>()
        var grounding by mutableStateOf<GroundingSetting?>(null)
        compose.setContent {
            DeveloperOptionsScreen(SpeedFlags.OFF, onSpeed = {}, onBack = {}, grounding = grounding, onGrounding = { toggled += it })
        }
        compose.onNodeWithText(GroundingCopy.TITLE).assertDoesNotExist()
        grounding = GroundingSetting("qwen-vl-max", verified = false)
        scrollTo(GroundingCopy.TITLE)
        compose.onNodeWithText(GroundingCopy.TITLE).performClick()
        assertEquals(listOf(true), toggled)
    }

    private class Calls { var reset = 0; val network = mutableListOf<Boolean>() }

    private fun advanced(status: SandboxStatus, network: Boolean = false, isolationIssue: Boolean = false): Calls {
        val c = Calls()
        compose.setContent {
            Column {
                AdvancedSection(
                    status = status, networkAllowed = network, isolationIssue = isolationIssue,
                    onNetworkChange = { c.network += it }, onReset = { c.reset++ },
                )
            }
        }
        return c
    }

    @Test
    fun unsupportedHidesAdvanced() {
        advanced(SandboxStatus.Unsupported("Not supported on this device (needs arm64)"))
        compose.onAllNodesWithText(SandboxCopy.NETWORK_TITLE).assertCountEquals(0)
        compose.onAllNodesWithText("Reset environment").assertCountEquals(0)
    }

    @Test
    fun advancedHasNoInstallOrSandboxWording() {
        advanced(SandboxStatus.NotInstalled)
        compose.onNodeWithText(SandboxCopy.NETWORK_TITLE).assertIsDisplayed()
        compose.onNodeWithText("Reset environment").assertIsDisplayed()
        for (t in listOf("Sandbox", "Install sandbox", "Package sources", "Clear workspace")) compose.onAllNodesWithText(t, substring = true).assertCountEquals(0)
    }

    @Test
    fun resetAsksFirst() {
        val c = advanced(SandboxStatus.Ready(network = false))
        compose.onNodeWithText("Reset environment").performClick()
        assertEquals(0, c.reset)
        compose.onNodeWithText(SandboxCopy.RESET_BODY).assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(0, c.reset)
        compose.onNodeWithText("Reset environment").performClick()
        compose.onNodeWithText("Reset").performClick()
        assertEquals(1, c.reset)
    }

    @Test
    fun isolationIssueShown() {
        advanced(SandboxStatus.Ready(network = true), network = true, isolationIssue = true)
        compose.onNodeWithText(SandboxCopy.NETWORK_EXPLAIN).assertIsDisplayed()
        compose.onNodeWithText(SandboxCopy.ISOLATION_UNAVAILABLE).assertIsDisplayed()
    }

    @Test
    fun networkToggleReportsChange() {
        val c = advanced(SandboxStatus.Ready(network = false))
        compose.onNodeWithTag("sandbox-network").performClick()
        assertTrue(c.network == listOf(true))
    }

    /** Used space: one row per chat workspace; those with a running task say they cannot be cleared and cannot be tapped; clearing asks first, and calls back only after confirming. */
    @Test
    fun usageClearsAWorkspaceOnlyAfterConfirming() {
        val usage = com.ganguydhrubo.aira.cap.sandbox.SandboxUsage(
            runtime = 300L shl 20, skills = 2L shl 20,
            workspaces = listOf(
                com.ganguydhrubo.aira.cap.sandbox.WorkspaceUsage("c-a", "a", "Track parcel", 5L shl 20, busy = true),
                com.ganguydhrubo.aira.cap.sandbox.WorkspaceUsage("c-b", "b", "Tidy spreadsheet", 1L shl 20, busy = false),
                com.ganguydhrubo.aira.cap.sandbox.WorkspaceUsage("c-gone", null, null, 1024, busy = false),
            ),
        )
        val cleared = mutableListOf<String>()
        var all = 0
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AdvancedSection(
                    status = SandboxStatus.Ready(network = false), networkAllowed = false, isolationIssue = false,
                    onNetworkChange = {}, onReset = {}, usage = usage,
                    onClearWorkspace = { cleared += it.dirName }, onClearAll = { all++ },
                )
            }
        }
        compose.onNodeWithText(SandboxCopy.USAGE_TITLE).assertExists()
        compose.onNodeWithText("Deleted chat").assertExists()
        compose.onNodeWithText("A task is running in this chat; it can’t be cleared now").assertExists()
        compose.onNodeWithText("Track parcel").performScrollTo().performClick()
        compose.onAllNodesWithText(SandboxCopy.CLEAR_TITLE).assertCountEquals(0)
        compose.onNodeWithText("Tidy spreadsheet").performScrollTo().performClick()
        compose.onNodeWithText(SandboxCopy.CLEAR_TITLE).assertIsDisplayed()
        assertEquals(emptyList<String>(), cleared)
        compose.onNodeWithText(SandboxCopy.CLEAR).performClick()
        assertEquals(listOf("c-b"), cleared)
        compose.onNodeWithText(SandboxCopy.CLEAR_ALL).performScrollTo().performClick()
        compose.onNodeWithText(SandboxCopy.CLEAR_ALL_BODY).assertIsDisplayed()
        compose.onNodeWithText(SandboxCopy.CLEAR).performClick()
        assertEquals(1, all)
    }

    @Test
    fun phoneOpsPageShowsShizukuStatusTransportChipsAndGuide() {
        var statusState by mutableStateOf(
            ready.copy(
                shellTransport = ShellTransport.Auto,
                shizuku = ShizukuPlatformState(installed = false, running = false, permissionGranted = false),
                wirelessPaired = false,
            ),
        )
        var selectedTransport: ShellTransport? = null
        var grants = 0
        var guides = 0
        var refreshes = 0
        compose.setContent {
            PhoneOpsScreen(
                status = statusState,
                androidRelease = "14",
                onProblem = {},
                onRepair = {},
                onUnpair = {},
                onBack = {},
                onSelectTransport = { selectedTransport = it; statusState = statusState.copy(shellTransport = it) },
                onGrantShizuku = { grants++ },
                onOpenShizukuGuide = { guides++ },
                onRefreshShizuku = { refreshes++ },
            )
        }
        compose.onNodeWithTag("phone-shizuku-status").assertExists()
        compose.onNodeWithText("Not installed").assertExists()
        compose.onNodeWithTag("phone-shizuku-guide").performScrollTo().performClick()
        assertEquals(1, guides)

        compose.onNodeWithTag("phone-transport-Shizuku").performScrollTo().performClick()
        assertEquals(ShellTransport.Shizuku, selectedTransport)

        statusState = statusState.copy(
            shizuku = ShizukuPlatformState(installed = true, running = false, permissionGranted = false),
        )
        compose.onNodeWithText("Installed · Not running").assertExists()
        compose.onNodeWithTag("phone-shizuku-guide").performScrollTo().assertExists()

        statusState = statusState.copy(
            shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = false),
        )
        compose.onNodeWithText("Running · Permission needed").assertExists()
        compose.onNodeWithTag("phone-shizuku-guide").assertDoesNotExist()
        compose.onNodeWithTag("phone-shizuku-action").performScrollTo().performClick()
        assertEquals(1, grants)

        statusState = statusState.copy(
            shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true),
        )
        compose.onNodeWithText("Running · Permission granted").assertExists()
        assertTrue(refreshes >= 1)
    }

    /** Phone control: the jargon subtitle and the catalog note for repairing the connection are removed, the system version uses the version number in place of "Supported", and the warning about dangerous consequences stays. */
    @Test
    fun phoneOpsOmitsRedundantSubtitles() {
        compose.setContent { PhoneOpsScreen(ready, "14", onProblem = {}, onRepair = {}, onUnpair = {}, onBack = {}) }
        compose.onAllNodesWithText("Reads and controls", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("after changing phone settings", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Supported").assertCountEquals(0)
        compose.onNodeWithText("Android 14").assertIsDisplayed()
    }

    /** When Shizuku is ready the diagnostics disk read is hidden, and it still appears when it is not ready. */
    @Test
    fun phoneOpsShizukuReadyHidesDiagnostic() {
        var status by mutableStateOf(ready.copy(shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = true)))
        compose.setContent { PhoneOpsScreen(status, "14", onProblem = {}, onRepair = {}, onUnpair = {}, onBack = {}) }
        compose.onAllNodesWithText("Installed", substring = true).assertCountEquals(0)
        status = status.copy(shizuku = ShizukuPlatformState(installed = false, running = false, permissionGranted = false))
        compose.onAllNodesWithText("Installed", substring = true).assertCountEquals(1)
    }

    /** Task running: the subtitles for the plain switches and the cost note are removed; the 4 limit values are still shown (moved to the end of the row). */
    @Test
    fun duringWorkOmitsRedundantSubtitles() {
        compose.setContent {
            DuringWorkScreen(true, {}, true, {}, parallel = null, onParallelMax = {}, onBack = {},
                stepLimit = null, triggerRunMinutes = null, sandboxBudgetMinutes = 30, tokenBudget = null)
        }
        for (t in listOf("The screen stays on while a task runs", "Apps Aira is using stay silent", "Estimate DeepSeek API charges", "Tap and swipe in the small window")) {
            compose.onAllNodesWithText(t, substring = true).assertCountEquals(0)
        }
        // The 4 limit values are still shown: step / schedule / Token are "No limit", sandbox is "30 minutes"
        compose.onAllNodesWithText("No limit").assertCountEquals(3)
        compose.onNodeWithText("30 minutes").performScrollTo().assertIsDisplayed()
    }

    /** Notifications: the repeated explanation for the master switch and Do Not Disturb is removed, and the channel trigger timing stays. */
    @Test
    fun notificationsOmitsRedundantSubtitles() {
        compose.setContent { NotificationsScreen(ready, onFix = {}, onBack = {}) }
        compose.onAllNodesWithText("Aira can send notifications").assertCountEquals(0)
        compose.onAllNodesWithText("appear silently in the notification shade", substring = true).assertCountEquals(0)
        compose.onNodeWithText("When you need to take over, approve or answer").assertIsDisplayed()
    }

    /** Floating capsule: the two slider notes are removed, and the note explaining the differences between the three modes stays. */
    @Test
    fun capsuleOmitsSliderDetails() {
        compose.setContent { CapsuleScreen(CapsuleMode.DuringTasks, onMode = {}, onBack = {}) }
        compose.onAllNodesWithText("a few seconds after", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Overall scale", substring = true).assertCountEquals(0)
        compose.onNodeWithText("During tasks").assertIsDisplayed()
    }

    /** Advanced: the catalog note for web search is removed (the value at the end of the row is still shown). */
    @Test
    fun advancedOmitsWebSearchSubtitle() {
        compose.setContent { AdvancedSettingsContent(onBack = {}, webSearch = WebSearchConfig(), onOpenWebSearch = {}) }
        compose.onAllNodesWithText("Optional search service", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Web search").assertExists()
    }
}

