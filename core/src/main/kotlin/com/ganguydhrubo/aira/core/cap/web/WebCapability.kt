package com.ganguydhrubo.aira.core.cap.web

import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.core.capability.Capability
import com.ganguydhrubo.aira.core.capability.CapabilityKey
import com.ganguydhrubo.aira.core.capability.CapabilityStatus
import com.ganguydhrubo.aira.core.capability.PromptEnv
import com.ganguydhrubo.aira.core.screen.uistate.Surface
import com.ganguydhrubo.aira.core.screen.observation.Look
import com.ganguydhrubo.aira.core.net.UrlHost
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.ArgError
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.workspace.WorkspacePathCheck
import kotlinx.coroutines.CancellationException
import com.ganguydhrubo.aira.core.screen.uistate.sessions
import com.ganguydhrubo.aira.core.screen.uistate.DwellStop
import com.ganguydhrubo.aira.core.screen.uistate.IdleScroll
import com.ganguydhrubo.aira.core.screen.uistate.PlacePace

private const val EVIDENCE_PAGE_CHARS = 3000
private val HOST_RE = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")

/**
 * The built-in browser: the web version of the screen tools, plus open web page, read page, page script, download and upload; tools are provided only when a web port ([port]) is connected.
 * [workspacePath] is the workspace path check on upload (normalisation and symbolic link resolution are done on the app side).
 * [pacing] is the pacing of looking at pages one after another (see [PagePacing]): before page-changing actions the dwell on this page is made up; [sitePace] gives, by host name, what site knowledge says about browsing speed;
 * when [idle] is given the page is gently scrolled a few times during the dwell (see [IdleScroll]).
 */
internal class WebCapability(
    val port: WebPort?,
    val workspacePath: ((String) -> WorkspacePathCheck)?,
    pacing: PagePacing = PagePacing.Off,
    sitePace: (String) -> PlacePace = { PlacePace.NORMAL },
    idle: IdleScroll? = null,
) : Capability {
    override val id = WEB

    val dwell = PageDwell(pacing, sitePace, idle)

    override val folds = true

    override fun status(): CapabilityStatus = if (port != null) CapabilityStatus.Available else CapabilityStatus.Unavailable("no browser")

    override fun tools(): List<AgentTool> = WebGroup.tools

    /** This turn's words were asked about a page from the browser page (carrying the note of [AttachedPage]): that page is already the current tab, so the web group is expanded from the start. */
    override fun preload(task: String): Boolean = port != null && AttachedPage.has(task)

    /** The title, URL and selected text in the page note come from the web; after removing them what remains is what the user typed. */
    override fun userWords(text: String): String = AttachedPage.words(text)

    override val family = WEB_FAMILY

    override val surface = port?.let { p ->
        Surface(WEB_FAMILY, WebScreen(p, dwell), declaredTarget = ::declaredHost, targetNote = "the site host shown as currentSite (e.g. shop.example.com)",
            mode = { siteMode(p) })
    }

    /** Not given while the web group is collapsed. */
    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && WebGroup.tools.any { it.name in env.offered }) listOf(env.gate(Prompts.capability(WEB))) else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
        dwell.onWait = { ctx.pacedWaitMs += it }
        dwell.onIdleScroll = { ctx.idleScrolls += it }
        dwell.afterIdle = { ctx.sessions[id]?.reprobe() }
    }

    /** The user answered: the page cap for the same site is counted again (the user agreed to keep looking). */
    override fun onUserAnswered(ctx: ToolContext) = dwell.userAnswered()

    /** An outward action on the web: this one is not blocked by the page cap; after it succeeds the page cap of this site no longer counts (bulk contacting and applying go on until the site's own limit). */
    override fun onOutwardStart(ctx: ToolContext, site: String) = dwell.outwardStart(site)

    override fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) = dwell.outwardEnd(site, done)

    /** Look once more: the UI state of this page now, plus the beginning of the whole page body (the UI state has only the elements in the viewport). */
    override suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? {
        val p = port ?: return null
        return ctx.sessions[id]?.freshLook(withImage) { pageStart(p)?.let { webRead(it, null) } }
    }

    /** Confirms that the declared app is the site host name on the web (internationalised domain names in ASCII form), consistent with the packageName of web screen reading. */
    private fun declaredHost(app: String): String {
        val host = app.takeIf { it.isNotEmpty() && it.none { c -> c in "/:?#@\\ " } }?.let { UrlHost.of("https://$it") }
        if (host == null || !HOST_RE.matches(host))
            throw ArgError("app", "on the web surface, must be the site host shown as currentSite, e.g. shop.example.com")
        return host
    }

    /** The beginning of the whole page body. */
    private suspend fun pageStart(p: WebPort): String? {
        val text = try { p.readPage(EVIDENCE_PAGE_CHARS, 0, scrollLazy = false).text } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        return text?.takeIf { it.isNotBlank() }?.let { "Web page text (start):\n$it" }
    }

    /** The version the current tab uses now (mobile / desktop); null if it cannot be read. */
    private suspend fun siteMode(p: WebPort): String? = try { p.siteMode() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    /**
     * The web version of the screen tools reads and acts through it: the Back key is the page's back; the package name of screen reading is replaced with the site host name
     * (the confirmation gate checks "is the declared one the one in front of us" by it). On screen reading the address is handed to [dwell] to recognise a new page;
     * before actions that may change page (click, back, key press, scroll down, swipe) the dwell on this page is made up first, and typing, clearing and scrolling up do not wait.
     * Tapping by index, back, key press and scroll down are not done by screen coordinates, so the page can be gently scrolled a few times during the dwell; tapping by coordinates and swiping do not scroll during the dwell (the coordinates would no longer match).
     * When this site's pages in this task reach the cap, every action except scroll down is not done, and page_limit is reported.
     */
    private class WebScreen(private val port: WebPort, private val dwell: PageDwell) : ScreenPort by port {
        override suspend fun back(): ActionResult = paced(idle = true) { port.historyBack() }
        override suspend fun snapshot() = port.snapshot().withSite()
        override suspend fun peek() = port.peek().withSite()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = paced(idle = true) { port.tapRef(ref, snapshotId) }
        override suspend fun tapXY(x: Int, y: Int): ActionResult = paced(idle = false) { port.tapXY(x, y) }
        override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = paced(idle = true) { port.doubleTapRef(ref, snapshotId) }
        override suspend fun doubleTapXY(x: Int, y: Int): ActionResult = paced(idle = false) { port.doubleTapXY(x, y) }
        override suspend fun pressKey(keyCode: Int): ActionResult = paced(idle = true) { port.pressKey(keyCode) }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult =
            paced(idle = false) { port.swipe(x1, y1, x2, y2, durationMs) }

        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult {
            if (!down) return port.scroll(ref, snapshotId, false)
            // Scroll down reads the rest of this page: it scrolls even at the page cap; if the user interjects during the dwell it does not scroll
            try { dwell.before(port = port, gate = false) } catch (e: DwellStop) { return ActionResult.Failed(e.code, e.detail) }
            val mark = dwell.scrollMark(port)
            return port.scroll(ref, snapshotId, true).also { dwell.afterScroll(port, mark) }
        }

        /** First make up the dwell (at the page cap, or if the user interjects during the dwell, it is not done and page_limit or skipped_for_new_message is reported), then do [action]. */
        private suspend fun paced(idle: Boolean, action: suspend () -> ActionResult): ActionResult {
            try {
                dwell.before(port = port.takeIf { idle })
            } catch (e: DwellStop) {
                return ActionResult.Failed(e.code, e.detail)
            }
            return action()
        }

        private fun ScreenSnapshot.withSite() = web?.let { w ->
            dwell.seen(w.url)
            copy(packageName = UrlHost.of(w.url) ?: packageName)
        } ?: this
    }

    companion object {
        val KEY = CapabilityKey<WebCapability>(WEB)
    }
}

/** This task's web port; null if there is no web. */
internal val ToolContext.web: WebPort? get() = this[WebCapability.KEY]?.port

/** This task's page-by-page dwell; null if there is no web capability. */
internal val ToolContext.dwell: PageDwell? get() = this[WebCapability.KEY]?.dwell

internal val ToolContext.workspacePath: ((String) -> WorkspacePathCheck)? get() = this[WebCapability.KEY]?.workspacePath
