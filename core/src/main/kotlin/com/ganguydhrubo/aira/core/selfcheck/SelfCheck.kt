package com.ganguydhrubo.aira.core.selfcheck

/**
 * One item of the compatibility self-check. The order of the entries is the order they run; if an item in [needs] did not pass (failed or skipped) this item is skipped, with a note of which one is missing.
 * [key] is the English name in the report, [timeoutMs] is the longest this item may run (the whole self-check also has a total limit, see [SelfCheckRunner.TOTAL_BUDGET_MS]).
 */
enum class SelfCheck(val key: String, val timeoutMs: Long) {
    /** Device model, system version, processor architecture, memory, screen, whether wireless debugging exists, Aira's version. */
    DEVICE("device", 5_000),
    /** Accessibility is on and bound, notifications allowed, battery not restricted. */
    PERMISSIONS("permissions", 5_000),
    /** The built-in helper is running, how it was started, and how long a simple call takes round trip. */
    HELPER("helper", 15_000),
    /** Can create Aira's virtual display; whether it has its own focus from Android 14. */
    VIRTUAL_DISPLAY("virtual display", 10_000),
    /** Open Aira's own self-check page on the virtual display, then open system settings (look only, no tapping), and confirm they open on Aira's screen and not on the main screen. */
    APP_LAUNCH("app launch", 20_000),
    /** The self-check page's control tree can be read and the needed controls are all there; the virtual display's screenshot is not all black or all blank. */
    SCREEN_READING("screen reading", 10_000),
    /** On the self-check page, tap, type English and a non-Latin script, scroll, go back, and read back each one to verify. */
    ACTIONS("actions", 20_000),
    /** During the dozen or so seconds the self-check page keeps moving, the virtual display's picture keeps changing and the control tree can still be read. */
    STAYS_ALIVE("stays alive", 25_000),
    /** The task at the top of the main screen did not change from start to end. */
    MAIN_SCREEN("main screen", 5_000),
    /** The built-in browser opens a local web page (no network), reads the text, taps a button, and verifies. */
    BROWSER("browser", 15_000),
    /** In the sandbox, run `echo ok` and a line of Python (arm64 only; a runtime that is not ready counts as partly usable and is not installed on the spot). */
    SANDBOX("sandbox", 20_000),
    /** How many other user profiles (clone, work profile) can open apps inside them; counted only, apps not listed, private space not counted. */
    APP_COPIES("app copies", 10_000),
    ;

    /** The number in the report, starting from 1. */
    val number: Int get() = ordinal + 1

    /** The items that must pass first. */
    val needs: List<SelfCheck>
        get() = when (this) {
            DEVICE, PERMISSIONS, BROWSER, SANDBOX -> emptyList()
            HELPER -> listOf(DEVICE)
            VIRTUAL_DISPLAY -> listOf(HELPER)
            APP_LAUNCH -> listOf(PERMISSIONS, VIRTUAL_DISPLAY)
            SCREEN_READING -> listOf(APP_LAUNCH)
            ACTIONS -> listOf(SCREEN_READING)
            STAYS_ALIVE -> listOf(SCREEN_READING)
            MAIN_SCREEN -> listOf(VIRTUAL_DISPLAY)
            APP_COPIES -> listOf(HELPER)
        }
}

enum class CheckStatus {
    Pending, Running, Pass, Partial, Fail, Skipped;

    /** Passed: usable, or partly usable. Items that depend on it run as usual. */
    val passed: Boolean get() = this == Pass || this == Partial

    /** A conclusion has been reached (it will not change). */
    val final: Boolean get() = this != Pending && this != Running
}

/**
 * Which situation the one-line message to the user describes (the UI takes localised text by it; the report does not write it). All are general wordings: the cause plus a next step that can be taken.
 */
enum class Advice {
    /** The system version is below Android 12, so phone operation cannot be used. */
    PhoneTooOld,
    /** The system has no wireless debugging: start from a computer over USB instead. */
    NoWirelessDebugging,
    /** This environment has neither developer options nor wireless debugging, so apps on the phone cannot be operated; chat, web, files and calculation work as usual. */
    PhoneControlUnavailable,
    /** Accessibility is not on. */
    TurnOnAccessibility,
    /** Accessibility is on but not running: turn it off and on again. */
    RestartAccessibility,
    /** Notifications are not allowed: progress and "needs you" reminders cannot be seen. */
    AllowNotifications,
    /** Battery is restricted: it may be stopped in the background. */
    AllowBattery,
    /** The built-in helper is not running: finish the phone operation setup first. */
    SetUpPhoneControl,
    /** The virtual display cannot be created. */
    DisplayFailed,
    /** Below Android 14 the virtual display has no focus of its own, so the main screen's input focus may be briefly lost during background operation. */
    FocusShared,
    /** The page did not open on Aira's screen. */
    LaunchFailed,
    /** System settings opened on the main screen. */
    OpenedOnMainScreen,
    /** System settings is in use on your main screen, so this step did not go and open it. */
    SettingsInUse,
    /** The control tree cannot be read or controls are missing. */
    ReadFailed,
    /** The screenshot is all black or all blank. */
    BlankFrames,
    /** Tap, type, scroll or back did not take effect. */
    ActionFailed,
    /** The virtual display's picture stops moving after a while. */
    FramesStopped,
    /** The task at the top of the main screen changed. */
    MainScreenChanged,
    /** There is no usable WebView in the system. */
    NoWebView,
    /** The built-in browser did not read or did not tap successfully. */
    WebFailed,
    /** The sandbox exists only on arm64 phones. */
    SandboxUnsupported,
    /** The runtime is not ready yet. */
    SandboxNotPrepared,
    /** The command did not produce the expected result. */
    SandboxFailed,
    /** This item timed out. */
    TimedOut,
    /** This item hit an error. */
    Error,
    /** The time for the whole self-check ran out. */
    OutOfTime,
    /** The user cancelled. */
    Cancelled,
}

/**
 * The conclusion of one finished item. [detail] is a line of fact written into the report (English, with no personal data: no accounts, app lists, user content or serial numbers);
 * [advice] lets the UI give a localised plain-language line; usually empty when passed.
 */
data class CheckOutcome(val status: CheckStatus, val detail: String, val advice: Advice? = null) {
    companion object {
        fun pass(detail: String) = CheckOutcome(CheckStatus.Pass, detail)
        fun partial(detail: String, advice: Advice) = CheckOutcome(CheckStatus.Partial, detail, advice)
        fun fail(detail: String, advice: Advice) = CheckOutcome(CheckStatus.Fail, detail, advice)
        fun skipped(detail: String, advice: Advice? = null) = CheckOutcome(CheckStatus.Skipped, detail, advice)
    }
}

/** The current state of one item: not run yet, running, or a conclusion; [blockedBy] is the item that did not pass, which caused this one to be skipped. */
data class CheckResult(
    val check: SelfCheck,
    val status: CheckStatus = CheckStatus.Pending,
    val detail: String = "",
    val advice: Advice? = null,
    val blockedBy: SelfCheck? = null,
    val durationMs: Long = 0,
)

/**
 * The device facts at the head of the report, all from public system interfaces; they contain nothing that can identify a person, such as serial numbers or accounts.
 * [wirelessDebugging] whether the system has the wireless debugging item, null if it cannot be read reliably; [developerOptionsPage] whether the developer options page can be opened in the system, null if unknown.
 * [phoneControlUnavailable] means this environment has no way to start the helper (the same judgement as the setup page).
 */
data class DeviceFacts(
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdk: Int,
    val abis: List<String>,
    val ramBytes: Long,
    val screenWidth: Int,
    val screenHeight: Int,
    val wirelessDebugging: Boolean?,
    val appVersion: String,
    val appBuild: String,
    val developerOptionsPage: Boolean? = null,
    val phoneControlUnavailable: Boolean = false,
) {
    /** Model: when the model already carries the maker's name, write only the model. */
    val modelName: String get() = if (model.startsWith(manufacturer, ignoreCase = true)) model.trim() else "$manufacturer $model".trim()

    val arm64: Boolean get() = ARM64 in abis

    companion object {
        const val ARM64 = "arm64-v8a"
        /** Minimum system version for phone operation (Android 12). */
        const val MIN_PHONE_SDK = 31
        /** From Android 14 the virtual display can have its own focus. */
        const val OWN_FOCUS_SDK = 34
    }
}

/**
 * The Android capabilities the self-check needs. The implementation on the UI side is in app; unit tests swap in a fake.
 * Any item may be interrupted by a timeout or user cancel, so it must be able to stop promptly; errors may simply be thrown, and the running side records them as failures.
 */
interface SelfCheckPort {
    /** The facts of the first item "Device" (read-only system interfaces, fast). */
    suspend fun facts(): DeviceFacts

    /** Run one item (other than [SelfCheck.DEVICE]; that one is judged by [facts]). */
    suspend fun check(check: SelfCheck): CheckOutcome

    /** Release everything held during the run (virtual display, self-check page, web tab, helper connection). Called after finishing, cancelling or an error, and may be called more than once. */
    suspend fun release()
}
