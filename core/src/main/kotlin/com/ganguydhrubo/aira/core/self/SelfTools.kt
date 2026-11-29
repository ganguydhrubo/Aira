package com.ganguydhrubo.aira.core.self

import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.action.ActionRisk
import com.ganguydhrubo.aira.core.action.Risk as ApprovalRisk
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.ArgError
import com.ganguydhrubo.aira.core.tool.Args
import com.ganguydhrubo.aira.core.tool.Concurrency
import com.ganguydhrubo.aira.core.tool.Risk
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.ToolDef
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.tool.argStr
import com.ganguydhrubo.aira.core.tool.bool
import com.ganguydhrubo.aira.core.tool.fail
import com.ganguydhrubo.aira.core.tool.ok
import com.ganguydhrubo.aira.core.tool.str
import com.ganguydhrubo.aira.core.workspace.SandboxPaths
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Self tools: read its own state, open its own pages/files, send a notification, write the clipboard.
 *
 * These tools do not touch the screen (offScreen) and do not go through the phone/web screen gates; their authorisation is the setting
 * "Allow Aira to operate its own UI" in user settings, and for sensitive actions execute also asks the user at that moment through [com.ganguydhrubo.aira.core.tool.AskPort].
 * Phone tools still cannot touch Aira's own package (see ConfirmDecision.ownApp); this is not a way around it, but another front door.
 */
internal interface SelfTool : AgentTool {
    override val offScreen: Boolean get() = true
    override fun available(ctx: ToolContext) = ctx.config.self != null
}

private fun port(ctx: ToolContext): SelfPort =
    ctx.config.self ?: error("self tools are only offered to UI tasks")

private fun operate(ctx: ToolContext): SelfPort =
    ctx.config.selfOperate ?: error("self tools are only offered when the user allows it")

/** Read-only: its own state. */
internal object AiraStatus : SelfTool {
    override val verb = Verb.SelfStatus
    override val label = "View own state"
    override val risk = Risk.Read
    /** Read-only and does not touch the screen; takes the read-only call path, not the write entry. */
    override val offScreen = false
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("aira_status", Prompts.tool("aira_status"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val status = port(ctx).status()
        return ok { put("status", status.toJson()) }
    }
}

/** Open one of Aira's own pages; changes only the page in front of the user, changes no setting. */
internal object AiraOpenScreen : SelfTool {
    override val verb = Verb.SelfOpenScreen
    override val label = "Open an Aira page"
    override val risk = Risk.Write
    override val def = ToolDef(
        "aira_open_screen",
        Prompts.tool("aira_open_screen"),
        mapOf(
            "screen" to str("Which Aira screen to open.", SelfScreen.entries.map { it.wire }),
            "note" to str("Optional short reason shown to the user, in the user's language."),
        ),
        listOf("screen"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val wire = a.str("screen")!!
        val screen = SelfScreen.of(wire) ?: throw ArgError("screen", "must be one of ${SelfScreen.entries.joinToString("|") { it.wire }}")
        val note = a.str("note", max = 200)
        return ToolExecution(operate(ctx).openScreen(screen, note).toJson())
    }
}

/** Open a file in the workspace with the in-App viewer. */
internal object AiraOpenFile : SelfTool {
    override val verb = Verb.SelfOpenFile
    override val label = "Open file"
    override val risk = Risk.Write
    override val def = ToolDef(
        "aira_open_file",
        Prompts.tool("aira_open_file"),
        mapOf(
            "path" to str("Sandbox path of a file under /workspace, e.g. /workspace/out/report.pdf."),
            "name" to str("Optional display name; defaults to the file name."),
        ),
        listOf("path"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val path = a.str("path", max = 1000)!!
        if (!path.startsWith(SandboxPaths.WORKSPACE + "/") || path.split('/').any { it == ".." }) {
            return fail("invalid_path", "path must be a file under ${SandboxPaths.WORKSPACE}/")
        }
        val name = a.str("name", max = 200)
        return ToolExecution(operate(ctx).openFile(path, name).toJson())
    }
}

/** Send the user a notification; at most 3 per task. */
internal object AiraNotify : SelfTool {
    override val verb = Verb.SelfNotify
    override val label = "Send notification"
    override val risk = Risk.Write
    override val def = ToolDef(
        "aira_notify",
        Prompts.tool("aira_notify"),
        mapOf(
            "title" to str("Short notification title, in the user's language."),
            "body" to str("What happened, in one or two sentences, in the user's language."),
            "screen" to str("Optional Aira screen to open from the notification.", SelfScreen.entries.map { it.wire }),
        ),
        listOf("title", "body"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        if (ctx.selfNotifies >= MAX_NOTIFY) return fail("rate_limited", "At most $MAX_NOTIFY notifications per task.")
        val title = a.str("title", max = 120)!!
        val body = a.str("body", max = 500)!!
        val screen = a.str("screen")?.let { wire ->
            SelfScreen.of(wire) ?: throw ArgError("screen", "must be one of ${SelfScreen.entries.joinToString("|") { it.wire }}")
        }
        val result = operate(ctx).notify(title, body, screen)
        if (result.notified) ctx.selfNotifies++
        return ToolExecution(result.toJson())
    }

    private const val MAX_NOTIFY = 3
}

/** Write the clipboard; never read. */
internal object AiraCopy : SelfTool {
    override val verb = Verb.SelfCopy
    override val label = "Copy text"
    override val risk = Risk.Write
    override val def = ToolDef(
        "aira_copy",
        Prompts.tool("aira_copy"),
        mapOf("text" to str("The text to put on the clipboard.")),
        listOf("text"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val text = a.str("text", max = 4000)!!
        if (!operate(ctx).copy(text)) return fail("copy_failed", "The clipboard is not available.")
        return ok { put("copied", text.length) }
    }
}

/** Open a page in the browser the user can see; opens only when the user agrees at that moment. */
internal object AiraOpenInBrowser : SelfTool {
    override val verb = Verb.SelfOpenBrowser
    override val label = "Open in browser"
    override val risk = Risk.External
    override val approvalRisk = ApprovalRisk(ActionRisk.External)
    override val logged = true
    override val def = ToolDef(
        "aira_open_in_browser",
        Prompts.tool("aira_open_in_browser"),
        mapOf(
            "url" to str("http/https URL to open in the user's browser."),
            "show" to bool("Switch to the page now (default true). Background tabs need multi-tab support."),
        ),
        listOf("url"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val url = a.str("url", max = SelfUrlPolicy.MAX_URL)!!.trim()
        SelfUrlPolicy.check(url)?.let { return fail("invalid_url", it) }
        val show = a.bool("show", true)
        val port = operate(ctx)
        val state = port.browserState()
        if (state.loaned) return fail("page_in_use", "That page is borrowed by a task right now; do not take it over.")
        if (!show && !state.multiTab) return fail("not_supported", "Background tabs need multi-tab; open the page in the browser instead.")
        if (ctx.selfBrowserOps >= MAX_BROWSER) return fail("rate_limited", "At most $MAX_BROWSER browser actions per task.")
        val ask = ctx.ask ?: return fail("needs_user", "No one can be asked to approve opening the page; nothing was opened.")
        val consent = port.browserConsent(url, null, state.pageOpen && !state.multiTab)
        ctx.selfBrowserOps++
        val answer = ask.awaitAnswer(consent.prompt, listOf(consent.allow, consent.deny))
        if (answer != consent.allow) return fail("declined", "The user did not approve opening the page.")
        return ToolExecution(port.openInBrowser(url, show, a.str("reason", max = 200)).toJson())
    }

    override fun logTarget(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, ctx: ToolContext): String? =
        o.argStr("url")?.let(SelfUrlPolicy::host) ?: o.argStr("url")
}

/** Search with the browser's default search engine and open the results page. */
internal object AiraSearchInBrowser : SelfTool {
    override val verb = Verb.SelfSearch
    override val label = "Search in browser"
    override val risk = Risk.External
    override val approvalRisk = ApprovalRisk(ActionRisk.External)
    override val logged = true
    override val def = ToolDef(
        "aira_search_in_browser",
        Prompts.tool("aira_search_in_browser"),
        mapOf(
            "query" to str("What to search for, 1-200 characters."),
            "show" to bool("Switch to the results now (default true)."),
        ),
        listOf("query"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val query = a.str("query", max = 200)!!.trim()
        if (query.isEmpty()) return fail("invalid_query", "query must not be blank")
        val show = a.bool("show", true)
        val port = operate(ctx)
        val state = port.browserState()
        if (state.loaned) return fail("page_in_use", "That page is borrowed by a task right now; do not take it over.")
        if (!show && !state.multiTab) return fail("not_supported", "Background tabs need multi-tab; open the results in the browser instead.")
        if (ctx.selfBrowserOps >= MAX_BROWSER) return fail("rate_limited", "At most $MAX_BROWSER browser actions per task.")
        val ask = ctx.ask ?: return fail("needs_user", "No one can be asked to approve the search; nothing was opened.")
        val consent = port.browserConsent("", query, state.pageOpen && !state.multiTab)
        ctx.selfBrowserOps++
        val answer = ask.awaitAnswer(consent.prompt, listOf(consent.allow, consent.deny))
        if (answer != consent.allow) return fail("declined", "The user did not approve the search.")
        return ToolExecution(port.searchInBrowser(query, show).toJson())
    }

    override fun logTarget(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, ctx: ToolContext): String? = o.argStr("query")
}

/** Site registry: which are signed in, and which were recently blocked by a captcha/risk control. Read-only. */
internal object AiraSites : SelfTool {
    override val verb = Verb.SelfSites
    override val label = "View website sign-ins"
    override val risk = Risk.Read
    /** Takes the read-only call path, does not touch the screen. */
    override val offScreen = false
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("aira_sites", Prompts.tool("aira_sites"))

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val sites = operate(ctx).sites()
        return ok {
            putJsonArray("sites") {
                sites.forEach { s ->
                    addJsonObject {
                        put("host", s.host)
                        put("loggedIn", s.loggedIn)
                        if (s.challenged) put("challenged", true)
                    }
                }
            }
        }
    }
}

/** The page the user's browser is on right now; read-only. */
internal object AiraUserPage : SelfTool {
    override val verb = Verb.SelfUserPage
    override val label = "View the page being viewed"
    override val risk = Risk.Read
    override val offScreen = false
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("aira_user_page", Prompts.tool("aira_user_page"))

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val state = operate(ctx).browserState()
        return ok {
            put("pageOpen", state.pageOpen)
            state.host?.let { put("host", it) }
            state.title?.let { put("title", it) }
            state.url?.let { put("url", it) }
            put("loaned", state.loaned)
            put("multiTab", state.multiTab)
        }
    }
}

/** Open the "Sign in for Aira" page so the user can sign in themselves. */
internal object AiraLoginSite : SelfTool {
    override val verb = Verb.SelfLogin
    override val label = "Ask you to sign in to a website"
    override val risk = Risk.External
    override val approvalRisk = ApprovalRisk(ActionRisk.External)
    override val logged = true
    override val def = ToolDef(
        "aira_login_site",
        Prompts.tool("aira_login_site"),
        mapOf("host" to str("Site host to sign in to, e.g. example.com.")),
        listOf("host"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val raw = a.str("host", max = 300)!!.trim()
        val host = SelfUrlPolicy.hostOf(raw) ?: return fail("invalid_host", "host must be a site host such as example.com")
        val port = operate(ctx)
        val state = port.browserState()
        if (state.loaned) return fail("page_in_use", "That page is borrowed by a task right now; do not take it over.")
        if (ctx.selfBrowserOps >= MAX_BROWSER) return fail("rate_limited", "At most $MAX_BROWSER browser actions per task.")
        val ask = ctx.ask ?: return fail("needs_user", "No one can be asked to approve the sign-in page; nothing was opened.")
        val consent = port.loginConsent(host, state.pageOpen)
        ctx.selfBrowserOps++
        val answer = ask.awaitAnswer(consent.prompt, listOf(consent.allow, consent.deny))
        if (answer != consent.allow) return fail("declined", "The user did not approve opening the sign-in page.")
        return ToolExecution(port.loginSite(host).toJson())
    }

    override fun logTarget(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, ctx: ToolContext): String? = o.argStr("host")
}

/** The user says sign-in is done: check once and record the sign-in state. */
internal object AiraConfirmLogin : SelfTool {
    override val verb = Verb.SelfConfirmLogin
    override val label = "Check sign-in"
    override val risk = Risk.Write
    override val logged = true
    override val def = ToolDef("aira_confirm_login", Prompts.tool("aira_confirm_login"))

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        ToolExecution(operate(ctx).confirmLogin().toJson())
}

/** Favorite sites: list / add / remove; the change is reversible, and no consent is needed at that moment. */
internal object AiraFavorites : SelfTool {
    override val verb = Verb.SelfFavorites
    override val label = "Favorite sites"
    override val risk = Risk.Write
    override val logged = true
    override val def = ToolDef(
        "aira_favorites",
        Prompts.tool("aira_favorites"),
        mapOf(
            "op" to str("list (default), add, or remove.", listOf("list", "add", "remove")),
            "host" to str("Site host for add/remove, e.g. example.com."),
        ),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val op = a.str("op") ?: "list"
        if (op !in setOf("list", "add", "remove")) throw ArgError("op", "must be list, add or remove")
        val host = if (op == "list") null else {
            val raw = a.str("host", max = 300) ?: return fail("missing_host", "host is required for add and remove.")
            SelfUrlPolicy.hostOf(raw) ?: return fail("invalid_host", "host must be a site host such as example.com")
        }
        val list = operate(ctx).favorites(op, host)
        return ok {
            putJsonArray("favorites") {
                list.forEach { f ->
                    addJsonObject {
                        put("host", f.host)
                        put("loggedIn", f.loggedIn)
                    }
                }
            }
        }
    }

    override fun logTarget(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, ctx: ToolContext): String? =
        listOfNotNull(o.argStr("op"), o.argStr("host")).joinToString(" ").ifEmpty { null }
}

private const val MAX_BROWSER = 5

internal object SelfGroup {
    val tools: List<AgentTool> = listOf(
        AiraStatus, AiraOpenScreen, AiraOpenFile, AiraNotify, AiraCopy,
        AiraOpenInBrowser, AiraSearchInBrowser, AiraSites, AiraUserPage, AiraLoginSite, AiraConfirmLogin, AiraFavorites,
    )
}
