package com.ganguydhrubo.aira.plugin

import com.ganguydhrubo.aira.core.tool.ScriptRunner
import java.io.File

/**
 * Prompt hook: pass the assembled system prompt through the script of each plugin that has `promptTransform` enabled, in turn (the original prompt goes in on stdin, the rewritten one comes out on stdout).
 * A single script that times out after 3 seconds or exits non-zero lets the original prompt carry on; `AIRA_MODEL` goes into the script environment, scoped by model. The result is cached by (content + model).
 */
class PluginPromptHook(
    private val registry: PluginRegistry,
    private val runner: ScriptRunner,
    private val modelName: () -> String,
    private val env: () -> Map<String, String> = { emptyMap() },
    private val timeoutMs: Long = 3000,
) {
    private val cache = mutableMapOf<String, String>()

    suspend fun transform(prompt: String): String {
        val key = "$prompt\u0000${modelName()}"
        cache[key]?.let { return it }
        var out = prompt
        for (record in registry.enabledPlugins()) {
            val m = registry.manifest(record.id) ?: continue
            val scriptPath = m.promptTransform ?: continue
            val dir = registry.pluginDir(record.id) ?: continue
            val result = runner.runStdin(File(dir, scriptPath), out, env() + ("AIRA_MODEL" to modelName()), timeoutMs)
            if (!result.timedOut && result.exitCode == 0) out = result.stdout
        }
        cache[key] = out
        return out
    }
}
