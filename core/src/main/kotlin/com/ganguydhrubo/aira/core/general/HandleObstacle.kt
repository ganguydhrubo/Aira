package com.ganguydhrubo.aira.core.general

import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.tool.ArgError
import com.ganguydhrubo.aira.core.tool.Args
import com.ganguydhrubo.aira.core.tool.BARRIER_KINDS
import com.ganguydhrubo.aira.core.tool.Risk
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.ToolDef
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.tool.ok
import com.ganguydhrubo.aira.core.tool.str
import kotlinx.serialization.json.put

/** Says what is blocking the current app or web page, and gets the next step for how to handle it. */
internal object HandleObstacle : SurfaceAware {
    override val verb = Verb.HandleObstacle
    override val label = "Hit an obstacle"
    override val risk = Risk.Read
    override val withScreens = true
    override val def = ToolDef("handle_obstacle",
        Prompts.tool("handle_obstacle"),
        mapOf("kind" to str("What is in the way: popup = a promotion, guide or update dialog that can be closed; login = a sign-in wall; captcha = a human-verification puzzle; access_blocked = the app or site is limiting access (too many operations, an abnormal environment, or a verification that keeps coming back); payment = paying, entering a password or an identity check.", BARRIER_KINDS),
            "reason" to str("What on the screen shows it.")),
        listOf("kind"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        checkSurface(a, ctx)
        val k = a.str("kind")!!
        if (k !in BARRIER_KINDS) throw ArgError("kind", "must be one of ${BARRIER_KINDS.joinToString("|")}")
        a.str("reason", max = 300)
        return ok { put("kind", k); put("hint", hint(k)) }
    }

    private fun hint(kind: String): String = when (kind) {
        "popup" -> Feedback["barrier.popup"]
        "login" -> Feedback["barrier.login"]
        "captcha" -> Feedback["barrier.captcha"]
        "access_blocked" -> Feedback["barrier.access_blocked"]
        else -> Feedback["barrier.payment"]
    }
}
