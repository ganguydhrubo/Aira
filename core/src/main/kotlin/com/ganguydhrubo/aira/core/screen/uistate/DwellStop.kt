package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.run.SKIPPED_FOR_NEW_MESSAGE
import com.ganguydhrubo.aira.core.tool.FAILURE_MESSAGES
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.fail
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The pages looked at for this site in this task, or the screens changed in this app, reached the limit: no more page or screen changes (see [PageLimitReached]). */
const val PAGE_LIMIT = "page_limit"

/** The dwell before a page or screen change did not let this action proceed: the caller does not do it and reports by [code] (see [dwellStopped]). Shared by the web ([com.ganguydhrubo.aira.core.cap.web.PageDwell]) and in-app (the phone capability's dwell). */
internal sealed class DwellStop(message: String) : Exception(message) {
    abstract val code: String
    /** Detail attached after the note; null if none. */
    open val detail: String? get() = null
}

/** The pages coming from this site in this task, or the screens changed in this app that limits browsing speed, reached the limit: no more page or screen changes, answer or ask the user first. [site] is the website host name or the app package name. */
internal class PageLimitReached(val site: String, val pages: Int, val cap: Int, val scope: Scope) :
    DwellStop("Aira reached its per-task ${scope.label} budget for $site ($pages/$cap).") {
    enum class Scope(val wireName: String, val label: String) {
        APP_SCREENS("app_screens", "app screen"),
        WEB_PAGES("web_pages", "web page"),
    }

    override val code get() = PAGE_LIMIT
    override val detail get() = message
}

/** The user chimed in during the dwell: this one is not done, read that message first. */
internal class DwellInterrupted : DwellStop("The pause before this action was cut short by a new message from the user.") {
    override val code get() = SKIPPED_FOR_NEW_MESSAGE
}

/** The tool result for not doing this action: says why it stopped and what to do next (at the limit, attaches how many pages this site or app was looked at). */
internal fun dwellStopped(e: DwellStop): ToolExecution {
    val failure = fail(e.code, listOfNotNull(FAILURE_MESSAGES.getValue(e.code), e.detail).joinToString(" "))
    if (e !is PageLimitReached) return failure
    val budget = buildJsonObject {
        put("scope", e.scope.wireName)
        put("target", e.site)
        put("used", e.pages)
        put("limit", e.cap)
    }
    return failure.with(content = JsonObject(failure.content + ("navigationBudget" to budget)))
}
