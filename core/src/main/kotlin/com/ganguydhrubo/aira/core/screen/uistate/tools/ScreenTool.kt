package com.ganguydhrubo.aira.core.screen.uistate.tools

import com.ganguydhrubo.aira.core.screen.uistate.ScreenFamily
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.screen.uistate.PressKeys
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.screen.uistate.sessions

/**
 * One tool in a set of screen tools: the name is `<screen>_<verb>`, it acts only on the [family] screen (the dispatcher records it before the call).
 * The description uses the shared template prompts/tools/<verb>.md (this screen's own <screen>_<verb>.md when it has one), and the tools named in the template are all replaced with this set's names.
 */
internal abstract class ScreenTool(val family: ScreenFamily, val base: String) : AgentTool {
    final override val name: String = family.tool(base)
    override val capability: String get() = family.id
    /** In the phone set, the tools whose result is text can be called from the sandbox; those that look at images (picture results, need a vision model) are not opened. */
    override val sandboxCallable: Boolean get() = family.sandboxCallable && verb !in IMAGE_VERBS
    override val promptFile: String get() = if (base in family.ownPrompts) name else base

    /** Offered only when this screen has a port attached; [usable] is each tool's own extra condition. */
    final override fun available(ctx: ToolContext): Boolean = family.id in ctx.sessions && usable(ctx)

    protected open fun usable(ctx: ToolContext): Boolean = true

    /** The full description: {{verb}} in the template is replaced with the tool name in this set, and {{keys}} are the keys this screen can press. */
    protected fun describe(vararg vars: Pair<String, Any?>): String =
        Prompts.tool(promptFile, *(MIRRORED.map { it to family.tool(it) } + ("keys" to keyNames(family)) + vars).toTypedArray())

    override fun toString() = name

    companion object {
        private val IMAGE_VERBS = setOf(Verb.Screenshot, Verb.Describe, Verb.FindVisually)

        /** The verbs every screen has, in the order sent to the model. */
        val MIRRORED = listOf(
            "observe", "list_elements", "screenshot", "describe", "find_visually",
            "tap", "scroll", "swipe", "type_text", "clear_text", "back", "press_key", "diagnose",
        )

        /** The key names press_key can press on one screen. */
        fun keyNames(f: ScreenFamily): String =
            PressKeys.BY_NAME.filterValues { f.keys == null || it in f.keys }.keys.joinToString()

        /** The set of screen tools of one screen, in the order of [MIRRORED]. */
        fun of(f: ScreenFamily): List<AgentTool> = listOf(
            Observe(f), ListElements(f), Screenshot(f), Describe(f), FindVisually(f),
            Tap(f), Scroll(f), Swipe(f), TypeText(f), ClearText(f), Back(f), PressKey(f), Diagnose(f),
        ).also { tools -> check(tools.map { it.base } == MIRRORED) }
    }
}
