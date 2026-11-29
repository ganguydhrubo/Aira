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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Shares a workspace audio file to an app (ACTION_SEND + EXTRA_STREAM), opening its share page on Aira's display:
 * it only opens and does not send; the recipient and "send" are done by the model on that page with the screen tools, and sending still goes through the existing confirmation gate.
 */
internal object ShareAudio : PhoneTool {
    override val verb = Verb.ShareAudio
    override val label = "Share audio to app"
    override val risk = Risk.Write
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_share_audio", Prompts.tool("phone_share_audio"),
        mapOf(
            "package" to str("Exact package name of the app to share the audio to, e.g. com.example.app."),
            "path" to str("Workspace audio path, e.g. /workspace/out/audio/line.wav."),
            "text" to str("Optional caption to share with the audio, at most 2000 characters."),
        ),
        listOf("package", "path"))

    override fun available(ctx: ToolContext) = ctx.phone.screen.canShareAudio
    override fun offered(ctx: ToolContext) = available(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val p = a.str("package")!!
        if (!LinkPolicy.PACKAGE.matches(p)) throw ArgError("package", "must be an Android package name")
        val path = a.str("path", max = 500)!!.trim()
        val prefix = SandboxPaths.WORKSPACE + "/"
        if (!path.startsWith(prefix) || path.removePrefix(prefix).split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            throw ArgError("path", "must be a workspace audio path under $prefix")
        }
        val text = a.str("text", max = 2000)
        ctx.refusedPay = null
        val r = ctx.action(ctx.phone.screen.shareAudio(p, path, text))
        if (r.content["ok"] != JsonPrimitive(true)) return r
        ctx.appOpened = true
        return r
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? =
        (o["package"] as? JsonPrimitive)?.content

    override fun observations(o: JsonObject, r: ToolExecution, log: com.ganguydhrubo.aira.core.tool.EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        return listOfNotNull((o["package"] as? JsonPrimitive)?.content?.let { p ->
            Observation(ObsKind.Fact, "$name opened the audio share page of $p (not sent yet)", source = PHONE)
        })
    }
}
