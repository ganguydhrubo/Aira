package com.ganguydhrubo.aira.cap.phone.a11y

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.cap.phone.display.AgentDisplay
import com.ganguydhrubo.aira.cap.phone.display.LazyAgentDisplay
import com.ganguydhrubo.aira.shell.IAiraShell
import com.ganguydhrubo.aira.cap.phone.shell.ShellBinding
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import com.ganguydhrubo.aira.a11y.AiraAccessibilityService

/** Shared by real-device tests: the shell connection, the accessibility service, and AndroidScreen on a virtual display. Needs the built-in helper running (paired, wireless debugging on) and Aira's accessibility service enabled. */
object DeviceSupport {
    const val SETTINGS = "com.android.settings"
    const val TEST_PACKAGE = "com.ganguydhrubo.aira.test"
    private var connection: ShellBinding? = null
    private val phone get() = PhoneServices.of(InstrumentationRegistry.getInstrumentation().targetContext)

    /**
     * Shares the in-process shell connection with the app and holds it all along: if each binds and then unbinds, the side that unbinds first ends the shell service,
     * and the binder held by the other side becomes invalid.
     */
    @Synchronized
    fun shell(): IAiraShell {
        val c = connection ?: phone.sharedShell.acquire().also {
            connection = it
            rebindAccessibility()
        }
        return awaitShell(c)
    }

    /** Waits for the connection to get a live helper; if it never does it fails with the current state, prompting to pair first. After the helper is killed the watchdog needs a while to restart it, and before the disconnect callback arrives it may still hold a dead binder. */
    fun awaitShell(c: ShellBinding, timeoutMs: Long = 30_000): IAiraShell = runBlocking {
        withTimeoutOrNull(timeoutMs) { c.shell.filterNotNull().first { it.asBinder().pingBinder() } }
    } ?: error(
        "Aira's phone helper is not running (status=${phone.shellControl.status.value}): " +
            "pair it once in Aira (Phone setup) with Wireless debugging on, keep Wireless debugging on, then rerun",
    )

    /** When the service has dropped (the earlier test ended this process's binding and so on) first prompt the system to rebind, then wait for it to connect. */
    fun service(): ScreenAccessibility {
        if (ScreenAccessibility.instance.value == null) rebindAccessibility()
        return runBlocking {
            withTimeoutOrNull(10_000) { ScreenAccessibility.instance.filterNotNull().first() }
        } ?: error("Aira accessibility service is not enabled")
    }

    class Agent(val display: AgentDisplay, val screen: AndroidScreen) {
        fun release() = display.release()
    }

    fun newAgent(): Agent {
        val shell = shell()
        val d = AgentDisplay(shell, 720, 1600, 320, InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.hardware.display.DisplayManager::class.java))
        return Agent(d, AndroidScreen(service(), shell, ready(d)))
    }

    /** A display already built: the test builds the display itself first (and may also put an app on it first), so screen reading need not wait for phone_launch_app. */
    fun ready(d: AgentDisplay): LazyAgentDisplay = LazyAgentDisplay(d.width, d.height) { d }.also { runBlocking { it.get() } }

    /**
     * When the test is launched the system force-stops this app, so the accessibility service is recorded as crashed and is no longer rebound automatically.
     * When it is already enabled it is taken off the enabled list and put back, prompting the system to bind again; when not enabled nothing is done.
     */
    private fun rebindAccessibility() {
        if (ScreenAccessibility.instance.value != null) return
        val key = "enabled_accessibility_services"
        val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        val full = "$pkg/${AiraAccessibilityService::class.java.name}"
        // A component name has two notations, "package/.class" and the full class name; the app's own recovery (PermissionCommands.accessibilityService) writes the short form, so both must be recognised, otherwise the rebind is skipped
        val short = "$pkg/" + AiraAccessibilityService::class.java.name.removePrefix("$pkg.")
        val enabled = sh("settings get secure $key").trim().split(':')
        if (enabled.none { it == full || it == short }) return
        try {
            sh("settings put secure $key ${enabled.filter { it != full && it != short }.joinToString(":").ifEmpty { "\"\"" }}")
            Thread.sleep(500)
        } finally {
            sh("settings put secure $key ${enabled.joinToString(":")}")
        }
    }

    fun sh(cmd: String): String {
        // Do not suppress other accessibility services, otherwise Aira's service would be paused during the test
        val ua = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val pfd = ua.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
    }

    /** Opens a page from the test package on the virtual display (given by class, the class name matching the one registered in the manifest). */
    fun startTestActivity(displayId: Int, activity: Class<out android.app.Activity>) {
        sh("am start --display $displayId -n $TEST_PACKAGE/${activity.name}")
    }

    /**
     * Main screen state: the system's top focused display, the focused window and focused Activity of display 0, and the top task on the main screen.
     * None of these should change when the agent does anything on the virtual display.
     */
    fun mainScreenState(shell: IAiraShell): String {
        val topDisplay = sh("dumpsys window").lines().map { it.trim() }
            .firstOrNull { it.startsWith("mTopFocusedDisplayId=") }
        checkNotNull(topDisplay) { "mTopFocusedDisplayId not found in dumpsys window" }
        val section = sh("dumpsys window displays").substringAfter("Display: mDisplayId=0", "")
            .substringBefore("Display: mDisplayId=").lines().map { it.trim() }
        val focus = section.firstOrNull { it.startsWith("mCurrentFocus=") }
        checkNotNull(focus) { "mCurrentFocus not found for display 0" }
        val focusedApp = section.firstOrNull { it.startsWith("mFocusedApp=") }
            ?.let { Regex("u0 (\\S+)").find(it)?.groupValues?.get(1) }
        return "$topDisplay $focus focusedApp=$focusedApp topTask=${shell.topTaskId(android.view.Display.DEFAULT_DISPLAY)}"
    }

    fun <T : Any> pollUntil(timeoutMs: Long, block: () -> T?): T? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            block()?.let { return it }
            Thread.sleep(100)
        }
        return block()
    }
}
