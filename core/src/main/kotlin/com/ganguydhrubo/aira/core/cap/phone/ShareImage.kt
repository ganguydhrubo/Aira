package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.tool.ArgError
import com.ganguydhrubo.aira.core.tool.Args
import com.ganguydhrubo.aira.core.tool.LinkPolicy
import com.ganguydhrubo.aira.core.tool.Risk
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.ToolDef
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.tool.str
import com.ganguydhrubo.aira.core.screen.uistate.action
import com.ganguydhrubo.aira.core.workspace.SandboxPaths
import kotlinx.serialization.json.JsonPrimitive

/**
 * Shares an image in the workspace to an app (ACTION_SEND + EXTRA_STREAM), opening its share page on Aira's display:
 * it only opens and does not send; the recipient and "send" are done by the model on that page with the screen tools, and sending still goes through the existing confirmation gate.
 */
internal object ShareImage : PhoneTool {
    override val verb = Verb.ShareImage
    override val label = "Share image to app"
    override val risk = Risk.Write
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_share_image", Prompts.tool("phone_share_image"),
        mapOf(
            "package" to str("Exact package name of the app to share the image to, e.g. com.example.app."),
            "path" to str("Workspace image path, e.g. /workspace/out/images/cat.png or /workspace/inbox/photo.jpg."),
            "text" to str("Optional caption to share with the image, at most 2000 characters."),
        ),
        listOf("package", "path"))

    override fun available(ctx: ToolContext) = ctx.phone.screen.canShareImage
    override fun offered(ctx: ToolContext) = available(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val p = a.str("package")!!
        if (!LinkPolicy.PACKAGE.matches(p)) throw ArgError("package", "must be an Android package name")
        val path = a.str("path", max = 500)!!.trim()
        val prefix = SandboxPaths.WORKSPACE + "/"
        if (!path.startsWith(prefix) || path.removePrefix(prefix).split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            throw ArgError("path", "must be a workspace image path under $prefix")
        }
        val text = a.str("text", max = 2000)
        // After switching apps, a payment declaration that was refused earlier is no longer for this one
        ctx.refusedPay = null
        val r = ctx.action(ctx.phone.screen.shareImage(p, path, text))
        if (r.content["ok"] != JsonPrimitive(true)) return r
        ctx.appOpened = true
        return r
    }

    override fun logTarget(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, ctx: ToolContext) =
        (o["package"] as? JsonPrimitive)?.content

    override fun observations(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, log: com.ganguydhrubo.aira.core.tool.EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        return listOfNotNull((o["package"] as? JsonPrimitive)?.content?.let { p ->
            Observation(ObsKind.Fact, "$name opened the image share page of $p (not sent yet)", source = PHONE)
        })
    }
}
