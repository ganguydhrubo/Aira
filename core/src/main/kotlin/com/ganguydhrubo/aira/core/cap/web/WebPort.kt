package com.ganguydhrubo.aira.core.cap.web

import com.ganguydhrubo.aira.core.screen.uistate.KeyCombo
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import kotlinx.serialization.json.JsonObject
import com.ganguydhrubo.aira.core.screen.uistate.PageDialog

data class TabInfo(val tabId: String, val url: String, val title: String, val current: Boolean)

/**
 * [externalLink]: the page wanted to jump to an app (intent:/custom scheme/app store), and did not jump.
 * [settled]: with DevTools, true if after loading the network went idle and the page went quiet, false if it hit the limit and was still not quiet; null without DevTools.
 * [netError]: the error code the browser gave when the main document did not open (such as net::ERR_NAME_NOT_RESOLVED); null if it opened.
 * [upgradedFrom]: when plain http was refused and https was used to retry, the original http URL.
 * [download]: the URL is actually a file and this open turned into a download; its download record.
 */
data class NavResult(
    val tab: TabInfo,
    val loaded: Boolean,
    val httpStatus: Int?,
    val newTab: Boolean,
    val externalLink: ExternalLink?,
    val settled: Boolean? = null,
    val netError: String? = null,
    val upgradedFrom: String? = null,
    val download: DownloadInfo? = null,
    /** A dialog popped up while loading and is still waiting for an answer (the load wait stopped as soon as it appeared). */
    val dialog: PageDialog? = null,
)

/**
 * One segment of the whole page body; [links], [images] are (text or caption, address); [nextOffset] is the start of the next segment, null once everything is read.
 * [quality] is the quality signal of the page read (present when read by [PageRead]); [netError] is the error code the browser gave when opening a URL in a background tab failed.
 */
data class PageText(
    val url: String,
    val title: String,
    val text: String,
    val links: List<Pair<String, String>>,
    val images: List<Pair<String, String>>,
    val truncated: Boolean,
    val nextOffset: Int?,
    val quality: ReadQuality? = null,
    val netError: String? = null,
)

/** [file] is the sandbox path /workspace/downloads/<name>; [status] is done|failed|running. */
data class DownloadInfo(val file: String, val bytes: Long, val mime: String?, val status: String, val error: String?)

/**
 * Result of web_keep_open: when [keep] is true this page ([tabId], [url], title, site [host]) stays running in the background after the task ends,
 * for at most [hours] hours; [replaces] is the site of the other page currently kept (it is closed when the task ends), null if none. When [keep] is false the page keeping in this task was undone.
 */
data class KeepOpenResult(
    val keep: Boolean,
    val tabId: String?,
    val url: String?,
    val title: String?,
    val host: String?,
    val hours: Int,
    val replaces: String? = null,
)

/** The current tab is the page the user is viewing in Aira's browser (borrowed): it does not close with the task anyway, so there is no need to keep it. */
class WebTabIsUsers(val tabId: String) : Exception("tab $tabId is the user's own page")

/** Result of web_site_mode: [host] the site of the current page, [mobile] now using the mobile version, [reloaded] the current page was reloaded with the new version. */
data class SiteModeResult(val host: String, val mobile: Boolean, val reloaded: Boolean)

sealed interface EvalJs {
    /** [json] is the result after masking and truncation; [fresh]: the tab's read world was newly built this time, and whatever was stored in state before is gone. */
    data class Ok(val json: String, val truncated: Boolean, val fresh: Boolean = false) : EvalJs

    /**
     * [error] is script_error|timeout|read_only (the script wanted to change the page)|invalid_selector|blocked_network|blocked_navigation|
     * limit_exceeded|network_error|too_large|navigated (the page got a new document)|devtools_unavailable|no_tab_open.
     */
    data class Failed(val error: String, val message: String) : EvalJs
}

/** The condition of web_wait_for; [wire] is the form used in the tool parameters. */
enum class WaitKind(val wire: String) {
    TEXT_PRESENT("text_present"), TEXT_ABSENT("text_absent"), NETWORK_IDLE("network_idle"), URL_CONTAINS("url_contains");

    companion object {
        fun of(wire: String): WaitKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** [met]: the condition held within the time limit; [url] is the address at the end. */
data class WaitOutcome(val met: Boolean, val waitedMs: Long, val url: String?)

/** The current tab has no DevTools session (system does not support it, cannot connect): the tool result for tools that need the network log is devtools_unavailable. */
class DevtoolsUnavailable : Exception("devtools unavailable")

/** Web tab: on the same interface as phone screen reading/operation, plus web-only navigation, page reading, tabs, download and upload. */
interface WebPort : ScreenPort {
    suspend fun navigate(url: String, newTab: Boolean): NavResult
    /** [scrollLazy]: scroll through lazy-loaded content before reading to trigger it (this touches the page); false when gathering evidence for checking, read only without scrolling. */
    suspend fun readPage(maxChars: Int, offset: Int, scrollLazy: Boolean = true): PageText

    /**
     * The way web_read_page reads: with quality signals and folded list blocks; when [PageRead.url] is given it opens in a temporary background tab and closes after reading, leaving the current tab alone.
     * When background reading is not supported, giving a url throws [UnsupportedOperationException].
     */
    suspend fun read(req: PageRead): PageText =
        if (req.url == null) readPage(req.maxChars, req.offset, req.lazy) else throw UnsupportedOperationException("background reads are not available")
    /**
     * Read script: runs [script] read-only in the read world of the current tab's real page (see [ReadScriptProtocol]), limit [timeoutMs];
     * [args] are the arguments of the site command (args in the script). Several calls on the same tab and same document share state.
     * When DevTools is unusable it reports devtools_unavailable and does not fall back to anything else.
     */
    suspend fun evaluate(script: String, timeoutMs: Long, args: JsonObject? = null): EvalJs
    suspend fun tabs(): List<TabInfo>
    suspend fun switchTab(tabId: String): TabInfo?
    suspend fun closeTab(tabId: String): Boolean
    /** Throws [UnsupportedOperationException] when downloads are not connected yet; the tool result is downloads_unavailable. */
    suspend fun downloads(): List<DownloadInfo>
    suspend fun upload(ref: String, snapshotId: String, paths: List<String>): ActionResult
    suspend fun historyBack(): ActionResult
    /**
     * Switches the current tab's site to the mobile or desktop version of web pages (desktop by default), remembered per site, and reloads the current page.
     * Null if no web page is open; throws [UnsupportedOperationException] when not supported.
     */
    suspend fun setSiteMode(mobile: Boolean): SiteModeResult? = throw UnsupportedOperationException("site mode is not available")

    /**
     * Keeps the current tab running after the task ends ([keep] false undoes the page keeping in this task). By default all tabs are closed at task end; the kept page stays for at most
     * [KeepOpenResult.hours] hours, and only one page is kept globally. Null if no web page is open; throws [WebTabIsUsers] when the current tab is the user's own page;
     * throws [UnsupportedOperationException] when not supported.
     */
    suspend fun keepOpen(keep: Boolean, reason: String): KeepOpenResult? = throw UnsupportedOperationException("keeping a page open is not available")

    /** The version the current tab uses now: `mobile` or `desktop`; null if no web page is open or unknown. */
    suspend fun siteMode(): String? = null

    /**
     * Runs [code] (an async function body) in the isolated world of the current tab's real page, and `aira.*` calls return to Aira through [bridge]; limit [timeoutMs].
     * When DevTools is unusable it reports devtools_unavailable and does not fall back to anything else.
     */
    suspend fun runScript(code: String, timeoutMs: Long, bridge: ScriptBridge): ScriptRun =
        ScriptRun.Failed(DEVTOOLS_UNAVAILABLE, "Page scripts need the page's DevTools connection, which is not available here.")

    // web_interact: actions that need a DevTools session; when it cannot connect it returns devtools_unavailable and does not pretend it was done
    suspend fun hover(at: WebPoint): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    suspend fun drag(from: WebPoint, to: WebPoint, steps: Int): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    /** Picks one item in a native drop-down; [option] is the displayed text or value of the option. */
    suspend fun selectOption(ref: String, snapshotId: String, option: String): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    /** Answers the page dialog waiting for an answer on the current tab (see [PageDialogs]); [text] only for prompt dialogs. With no dialog reports no_dialog. */
    suspend fun answerDialog(accept: Boolean, text: String?): ActionResult = ActionResult.Failed(NO_DIALOG)
    /** Presses a key combination once on the current focus. */
    suspend fun pressCombo(combo: KeyCombo): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    /** The XHR/fetch responses recorded on the current tab (without bodies), older first. Throws [DevtoolsUnavailable] without DevTools. */
    suspend fun captures(urlContains: String?, method: String?, sinceLastAction: Boolean): List<CapturedResponse> = throw DevtoolsUnavailable()

    /** Fetches one response, with the body when it can be fetched (JSON/text, not too large); null if it is not in the log. Throws [DevtoolsUnavailable] without DevTools. */
    suspend fun capture(id: String): CapturedResponse? = throw DevtoolsUnavailable()

    /** Waits for [kind] to hold, at most [timeoutMs]. Conditions that need the network throw [DevtoolsUnavailable] without DevTools. */
    suspend fun waitFor(kind: WaitKind, value: String?, timeoutMs: Long): WaitOutcome = throw DevtoolsUnavailable()

}

/** The landing point of web_interact: a screen-read index, or view pixel coordinates. */
sealed interface WebPoint {
    data class Ref(val ref: String, val snapshotId: String) : WebPoint
    data class Xy(val x: Int, val y: Int) : WebPoint
}

const val DEVTOOLS_UNAVAILABLE = "devtools_unavailable"
const val NO_DIALOG = "no_dialog"
/** The page has a dialog waiting for an answer: do no other action, answer first. */
const val DIALOG_OPEN = "dialog_open"

/** The current tab is being handed to the user (handover); methods that return something other than ActionResult report with it, and the tool result is handed_over. */
class WebTabHandedOver(val tabId: String) : Exception("tab $tabId is with the user")

/** A page dialog is up on the current tab (the page is stalled): methods that read the page or open a URL report with it, and the tool result is dialog_open. */
class WebDialogOpen(val tabId: String) : Exception("tab $tabId has a page dialog open")

/** The tab's render process crashed (or was reclaimed by the system) and the tab was destroyed; methods that return something other than ActionResult report with it, and the tool result is tab_crashed. */
class WebTabCrashed(val tabId: String) : Exception("tab $tabId crashed")
