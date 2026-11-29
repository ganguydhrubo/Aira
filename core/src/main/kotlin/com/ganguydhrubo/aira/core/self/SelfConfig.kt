package com.ganguydhrubo.aira.core.self

import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.Args
import com.ganguydhrubo.aira.core.tool.Concurrency
import com.ganguydhrubo.aira.core.tool.Risk
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.ToolDef
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.tool.fail
import com.ganguydhrubo.aira.core.tool.ok
import com.ganguydhrubo.aira.core.tool.str
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The only entry for the model to change Aira's own settings (implemented by the App; the core knows only these keys).
 *
 * What can be changed is decided by the App: **the model and keys, and deleting data, are never given** -- the former amounts to letting the model swap out its own brain and spend the user's money,
 * and the latter is irreversible. What is given is reversible preference items.
 *
 * When the user has not turned on "Allow Aira to change its own settings" this tool is not offered at all, so the model cannot reach it.
 */
interface SelfConfig {
    /** Which items can be changed now, and each one's value. */
    fun options(): List<Option>

    /** Change one item; [value] must be in [Option.choices]. Returns null on success, otherwise a one-sentence reason. */
    fun set(key: String, value: String): String?

    /** One setting; [label] is the name shown to people, [value] is the current value, and [choices] is the selectable values (empty means free text). */
    data class Option(val key: String, val label: String, val value: String, val choices: List<String> = emptyList())
}

const val SETTINGS_LIST = "settings_list"
const val SETTINGS_SET = "settings_set"

private fun port(ctx: ToolContext): SelfConfig =
    ctx.config.selfConfig ?: error("settings tools are only offered when the user allows it")

/** List the settings Aira can change itself: key, the name shown to people, current value, selectable values. Read-only. */
internal object SettingsList : AgentTool {
    override val verb = Verb.SettingsList
    override val label = "View settings"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) = ctx.config.selfConfig != null

    override val def = ToolDef(SETTINGS_LIST, Prompts.tool(SETTINGS_LIST), emptyMap(), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = ok {
        putJsonArray("settings") {
            port(ctx).options().forEach { o ->
                addJsonObject {
                    put("key", o.key); put("label", o.label); put("value", o.value)
                    if (o.choices.isNotEmpty()) putJsonArray("choices") { o.choices.forEach { add(it) } }
                }
            }
        }
    }
}

/** Change one of Aira's own settings; the key and value must both come from [SettingsList]. */
internal object SettingsSet : AgentTool {
    override val verb = Verb.SettingsSet
    override val label = "Change setting"
    override val risk = Risk.Write
    /** Does not touch the screen: it changes Aira's own settings, unrelated to the current task's screen. */
    override val offScreen = true

    override fun available(ctx: ToolContext) = ctx.config.selfConfig != null

    override val def = ToolDef(SETTINGS_SET, Prompts.tool(SETTINGS_SET), mapOf(
        "key" to str("The setting key from settings_list."),
        "value" to str("The new value, one of that setting's choices."),
    ), listOf("key", "value"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val key = a.str("key") ?: return fail("missing_key", "Give the setting key from settings_list.")
        val value = a.str("value") ?: return fail("missing_value", "Give the new value.")
        val problem = port(ctx).set(key, value)
        if (problem != null) return fail("bad_value", problem)
        return ok {
            put("key", key)
            put("value", port(ctx).options().firstOrNull { it.key == key }?.value ?: value)
        }
    }
}
