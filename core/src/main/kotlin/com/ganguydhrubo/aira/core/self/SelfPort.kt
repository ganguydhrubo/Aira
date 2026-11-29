package com.ganguydhrubo.aira.core.self

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The only entry for the model to look at and operate Aira itself (implemented by the App; the core knows only this data).
 *
 * The phone toolset cannot touch Aira's own package (see ownApp in [com.ganguydhrubo.aira.core.action.ConfirmDecision]):
 * it does not click "agree" for itself and does not change settings itself. This port is the front door and does only a few clear things:
 * read its own state, open its own pages/files, send a notification, write the clipboard. Each one is under the user's switch and the consent of that moment.
 */
interface SelfPort {
    /** Its own state right now. Contains only components and counts, no keys/tokens/other conversations' content/browsing history. */
    suspend fun status(): SelfStatus

    /** Open one of Aira's own pages. In the foreground it goes onto the navigation stack; in the background a notification is sent. */
    suspend fun openScreen(screen: SelfScreen, note: String? = null): SelfResult

    /** Open a file in this task's workspace with the in-App viewer ([path] looks like /workspace/...). */
    suspend fun openFile(path: String, name: String? = null): SelfResult

    /** Send the user a notification; when [screen] is not null it carries a "View" action. */
    suspend fun notify(title: String, body: String, screen: SelfScreen? = null): SelfResult

    /** Write text to the clipboard; write only, never read. */
    suspend fun copy(text: String): Boolean

    // ---- User browser (stage B) ----

    /** How the user's browser looks right now; read-only. */
    suspend fun browserState(): SelfBrowserState = SelfBrowserState()

    /** Open a page in the browser the user can see; when [show] is false it only goes into a background tab (needs multiple tabs). */
    suspend fun openInBrowser(url: String, show: Boolean, reason: String?): SelfResult =
        SelfResult(ok = false, reason = "not_supported")

    /** Search with the browser's default search engine and open the results page. */
    suspend fun searchInBrowser(query: String, show: Boolean): SelfResult =
        SelfResult(ok = false, reason = "not_supported")

    /** Site registry: sign-in state and the most recent captcha/risk-control records. */
    suspend fun sites(): List<SelfSite> = emptyList()

    /** Open the "Sign in for Aira" page so the user can sign in to [host] themselves. */
    suspend fun loginSite(host: String): SelfResult = SelfResult(ok = false, reason = "not_supported")

    /** The user says sign-in is done: check once and record the sign-in state. */
    suspend fun confirmLogin(): SelfResult = SelfResult(ok = false, reason = "not_supported")

    /** Favorite sites: list / add / remove; [host] is required for add/remove. Returns the list after the change. */
    suspend fun favorites(op: String, host: String?): List<SelfFavorite> = emptyList()

    /** The consent wording for opening a link (in the App's current language); when [query] is not null it is a search. */
    fun browserConsent(url: String, query: String?, replaces: Boolean): SelfConsent = SelfConsent("", "", "")

    /** The consent wording for signing in on the user's behalf. */
    fun loginConsent(host: String, replaces: Boolean): SelfConsent = SelfConsent("", "", "")
}

/** How the user's browser looks right now; does not include history. */
data class SelfBrowserState(
    val pageOpen: Boolean = false,
    val host: String? = null,
    val title: String? = null,
    val url: String? = null,
    /** This page is currently lent to a task (this task or another), and cannot be grabbed by force. */
    val loaned: Boolean = false,
    /** Whether multiple tabs are supported (with a single tab, show=false does not work). */
    val multiTab: Boolean = false,
)

/** One entry of the site registry. */
data class SelfSite(val host: String, val loggedIn: Boolean, val challenged: Boolean = false)

/** One cell of the favorite sites. */
data class SelfFavorite(val host: String, val loggedIn: Boolean)

/** The wording of one consent and its two options (already written in the App's language). */
data class SelfConsent(val prompt: String, val allow: String, val deny: String)

/** Aira's own top-level pages; only these are given, not advanced subpages such as permissions/root/developer. */
enum class SelfScreen(val wire: String) {
    Chat("chat"),
    Settings("settings"),
    Memory("memory"),
    Plans("plans"),
    Browser("browser"),
    Models("models"),
    Usage("usage"),
    Screens("screens"),
    About("about"),
    ;

    companion object {
        fun of(wire: String?): SelfScreen? = entries.firstOrNull { it.wire == wire }
    }
}

/** The result of one self action; the reason appears only on failure, and is for the model to see. */
data class SelfResult(
    val ok: Boolean,
    val opened: Boolean = false,
    /** The foreground has handed the request to the UI (the UI handles it afterwards). */
    val requested: Boolean = false,
    /** A notification was sent in the background, and it opens only when the user taps it. */
    val notified: Boolean = false,
    val foreground: Boolean = false,
    val reason: String? = null,
)

fun SelfResult.toJson(): JsonObject = buildJsonObject {
    put("ok", ok)
    if (opened) put("opened", true)
    if (requested) put("requested", true)
    if (notified) put("notified", true)
    put("foreground", foreground)
    reason?.let { put("reason", it) }
}

/**
 * Its own state. Fields are all nullable: what cannot be obtained is not written, and not guessed.
 * Name fields (model name, MCP server name, web page title) come from settings or websites, and are treated as data, not instructions.
 */
data class SelfStatus(
    val appVersion: String = "",
    val appBuild: String = "",
    val beta: Boolean = false,
    val sdk: Int = 0,
    val selfOperate: Boolean = false,
    val selfConfigure: Boolean = false,
    val foreground: Boolean = false,
    val mainModel: String? = null,
    val accessibility: String = "",
    val builtinShell: String = "",
    val notificationsAllowed: Boolean = false,
    val batteryUnrestricted: Boolean? = null,
    val browserAvailable: Boolean = false,
    val webSearchConfigured: Boolean = false,
    /** The site host name of the user's browser right now (given only when "operate itself" is on). */
    val userPageHost: String? = null,
    val userPageTitle: String? = null,
    val keptPages: Int = 0,
    /** The state of the task running in this conversation; null if none. */
    val taskState: String? = null,
    val taskStep: Int? = null,
    /** The number of tasks running in other conversations; only the count is given, not the content. */
    val otherRuns: Int = 0,
    /** The number of scheduled tasks of this conversation. */
    val plans: Int = 0,
    /** The version number when a new version exists; null if none. */
    val updateVersion: String? = null,
    val sandbox: String = "",
    val mcpInbound: Boolean = false,
    /** The names of external MCP servers; no addresses or tokens. */
    val mcpServers: List<String> = emptyList(),
    val relayEnabled: Boolean = false,
)

fun SelfStatus.toJson(): JsonObject = buildJsonObject {
    putJsonObject("app") {
        put("version", appVersion)
        put("build", appBuild)
        put("beta", beta)
        put("sdk", sdk)
    }
    putJsonObject("self") {
        put("operate", selfOperate)
        put("configure", selfConfigure)
        put("foreground", foreground)
    }
    putJsonObject("model") {
        mainModel?.let { put("main", it) }
        put("configured", mainModel != null)
    }
    putJsonObject("phone") {
        put("accessibility", accessibility)
        put("builtinShell", builtinShell)
        put("notifications", notificationsAllowed)
        batteryUnrestricted?.let { put("batteryUnrestricted", it) }
    }
    putJsonObject("web") {
        put("browser", browserAvailable)
        put("webSearch", webSearchConfigured)
        userPageHost?.let {
            putJsonObject("userPage") {
                put("host", it)
                put("title", userPageTitle.orEmpty())
            }
        }
        put("keptPages", keptPages)
    }
    putJsonObject("sandbox") { put("status", sandbox) }
    putJsonObject("mcp") {
        put("inbound", mcpInbound)
        putJsonArray("servers") { mcpServers.forEach { add(JsonPrimitive(it)) } }
    }
    putJsonObject("relay") { put("enabled", relayEnabled) }
    putJsonObject("tasks") {
        taskState?.let { put("thisConversation", it) }
        taskStep?.let { put("step", it) }
        put("otherConversations", otherRuns)
    }
    putJsonObject("plans") { put("thisConversation", plans) }
    updateVersion?.let { putJsonObject("update") { put("available", it) } }
}
