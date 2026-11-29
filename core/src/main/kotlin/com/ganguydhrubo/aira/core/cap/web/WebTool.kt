package com.ganguydhrubo.aira.core.cap.web

import com.ganguydhrubo.aira.core.screen.uistate.ScreenFamily
import com.ganguydhrubo.aira.core.screen.uistate.tools.ScreenTool
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.ToolContext

/** Web-specific tools: provided only when a web port is connected. */
internal interface WebTool : AgentTool {
    override val capability: String get() = WEB
    override fun available(ctx: ToolContext) = ctx.web != null
}

/** The id of the web capability, also the prefix of the web tool names. */
const val WEB = "web"

/** On the web press_key accepts only these keys: Enter, Backspace, Delete, Tab, arrow keys, page keys. */
private val KEYS = setOf(66, 160, 67, 112, 61, 19, 20, 21, 22, 92, 93)
private const val KEYS_HINT = "on a web page only Enter, Backspace, Delete, Tab, arrow and page keys are allowed"

/** The web's set of screen tools: screen-read indexes start with w, "where" reports the site; the experience route does not record what is done on the web. */
internal val WEB_FAMILY = ScreenFamily(
    WEB, snapshotPrefix = "w", placeKey = ScreenFamily.SITE_PLACE, keys = KEYS, keysHint = KEYS_HINT,
    ownPrompts = setOf("observe", "back"), emptyHint = "empty_page",
)

/** The web group: that set of screen tools, plus web-specific navigation, page reading, tabs, download and upload, scripts, waiting, and keeping this page after the task ends. In the order sent to the model. */
internal object WebGroup {
    val tools: List<AgentTool> = ScreenTool.of(WEB_FAMILY) + listOf(
        Navigate, ReadPage, EvaluateJs, RunSiteCommand, Tabs, Downloads, Upload, SiteMode, WebScriptTool, Interact, Capture, WebWaitFor, KeepOpen,
    )
}
