package com.ganguydhrubo.aira.eval

import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.cap.phone.a11y.AndroidScreen
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport
import com.ganguydhrubo.aira.core.eval.APP_CAPABILITIES
import com.ganguydhrubo.aira.core.eval.AppCapabilities
import com.ganguydhrubo.aira.core.eval.PROBE_ALLOWLIST
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.cap.phone.display.AgentDisplay
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import com.ganguydhrubo.aira.cap.web.PageScript
import com.ganguydhrubo.aira.cap.web.WebHost
import com.ganguydhrubo.aira.cap.web.WebSites
import com.ganguydhrubo.aira.cap.web.WebTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * The evaluator's own read-only look at the device: allowlisted probes, preconditions, and opening an App on the virtual screen after the task ends to find text.
 * [sh] runs a command as the shell identity; [loggedIn] is the file listing package names manually marked "signed in" (one package name per line).
 */
class EvalProbes(private val sh: (String) -> String, private val loggedIn: File) {

    /** Runs only the commands in [PROBE_ALLOWLIST]; the task file cannot write an arbitrary command into it. */
    fun run(name: String): String {
        val cmd = PROBE_ALLOWLIST[name] ?: error("probe not in allowlist: $name")
        return sh(cmd).trim()
    }

    /**
     * The Apps on this phone that can handle a kind of thing (see [APP_CAPABILITIES]): queried by standard Intent, with the default handler first.
     * The command is assembled only from the capability table, and the task file cannot write into it. A capability with no standard Intent returns empty.
     */
    fun appCandidates(capability: String): List<String> = APP_CAPABILITIES[capability].orEmpty()
        .flatMap { i -> AppCapabilities.commands(i).flatMap { cmd -> AppCapabilities.packagesIn(runCatching { sh(cmd) }.getOrDefault("")) } }
        .distinct()

    /**
     * `installed:<package name>`, `app:<capability>`, `signedIn:<package name or site>` (old forms `login:<package name>`, `site:<host name>`).
     * Sign-in state: for a site, only "the user has signed in within Aira" in the site registry counts (signed in under Settings "Website sign-in"); for an App, only the manual mark ([loggedIn]) counts,
     * and the evaluator does not judge an App's sign-in state for the user (there is no probe that is reliable for every App). Tasks that are not signed in are skipped, with "not signed in" as the reason.
     */
    fun requirementMet(req: String): Pair<Boolean, String> {
        val kind = req.substringBefore(':')
        val pkg = req.substringAfter(':', "")
        when (kind) {
            "site" -> return siteSignedIn(pkg)?.let { if (it) true to "" else false to "Not signed in: $pkg has not been signed in under Settings \"Website sign-in\"" }
                ?: (false to "Precondition is written incorrectly: $req")
            "signedIn" -> return if (siteSignedIn(pkg) == true || appMarked(pkg)) true to ""
                else false to "Not signed in: $pkg (a site must be signed in under Settings \"Website sign-in\", and an App must be marked in ${loggedIn.name})"
            "app" -> return if (appCandidates(pkg).isNotEmpty()) true to "" else false to "No App on this phone can handle \"$pkg\""
        }
        if (!PACKAGE.matches(pkg)) return false to "Precondition is written incorrectly: $req"
        return when (kind) {
            "installed" ->
                if (sh("pm path $pkg").contains("package:")) true to "" else false to "$pkg is not installed"
            "login" -> if (appMarked(pkg)) true to "" else false to "Not signed in: $pkg is not marked as signed in (${loggedIn.name})"
            else -> false to "Unknown precondition: $req"
        }
    }

    /** Apps manually marked as signed in (one package name per line). */
    private fun appMarked(pkg: String) = runCatching { loggedIn.readLines().map { it.trim() } }.getOrDefault(emptyList()).contains(pkg)

    /** A site was signed in under Settings "Website sign-in": the same registrable domain counts (when the registrable domain cannot be recognised the host names must be identical); null when the form is not a site. */
    private fun siteSignedIn(site: String): Boolean? {
        val host = WebUrlPolicy.host("https://$site") ?: return null
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val want = WebUrlPolicy.registrable(host) ?: host
        return WebSites.registry(ctx).list().any { it.loggedInByUser && (WebUrlPolicy.registrable(it.host) ?: it.host) == want }
    }

    /** Cold-start [pkg] (or open a deep link with it) on a new virtual screen, and read the screen until [text] is seen or timeout. */
    suspend fun screenHas(pkg: String, text: String, deepLink: String?): Boolean {
        require(PACKAGE.matches(pkg)) { "bad package: $pkg" }
        val shell = DeviceSupport.shell()
        val metrics = DisplayMetrics().also {
            InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
        }
        val display = AgentDisplay(shell, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.hardware.display.DisplayManager::class.java))
        try {
            val screen = AndroidScreen(DeviceSupport.service(), shell, DeviceSupport.ready(display))
            if (deepLink == null) {
                if (screen.openApp(pkg, cold = true) !is ActionResult.Ok) return false
            } else {
                // The link is passed to am only as data, and must not carry quotes that would assemble another command
                require('\'' !in deepLink && '\n' !in deepLink) { "bad deep link" }
                sh("am start --display ${display.displayId} -a android.intent.action.VIEW -d '$deepLink' -p $pkg")
            }
            val want = text.replace(WS, "")
            val end = System.currentTimeMillis() + SCREEN_WAIT_MS
            while (true) {
                val seen = screen.snapshot().elements.joinToString("") { it.name }.replace(WS, "")
                if (want in seen) return true
                if (System.currentTimeMillis() > end) return false
                delay(500)
            }
        } finally {
            display.release()
        }
    }

    /**
     * Open [url] in a new background web tab and read the whole page text (at most [WEB_PAGES] segments), looking for [text] (whitespace ignored).
     * Uses the aira web profile, with the same sign-in state as the Agent uses.
     */
    suspend fun webHas(url: String, text: String): Boolean {
        require(WebUrlPolicy.checkNavigable(url) == null) { "bad url: $url" }
        val instr = InstrumentationRegistry.getInstrumentation()
        val ctx = instr.targetContext
        val metrics = DisplayMetrics().also {
            ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
        }
        lateinit var host: WebHost
        lateinit var tab: WebTab
        withContext(Dispatchers.Main) {
            host = WebHost(ctx, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            tab = WebTab(ctx, "probe", "eval")
            host.attach(tab)
        }
        try {
            tab.load(url)
            val page = PageScript(tab)
            page.install()
            val want = text.replace(WS, "")
            var offset = 0
            repeat(WEB_PAGES) {
                val o = runCatching { Json.parseToJsonElement(page.readPage(30_000, offset)).jsonObject }.getOrNull() ?: return false
                val got = (o["text"] as? JsonPrimitive)?.content.orEmpty().replace(WS, "")
                if (want in got) return true
                offset = (o["nextOffset"] as? JsonPrimitive)?.intOrNull ?: return false
            }
            return false
        } finally {
            withContext(Dispatchers.Main + NonCancellable) {
                tab.destroy()
                host.close()
            }
        }
    }

    private companion object {
        const val WEB_PAGES = 5
        val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        val WS = Regex("\\s+")
        const val SCREEN_WAIT_MS = 10_000L
    }
}
