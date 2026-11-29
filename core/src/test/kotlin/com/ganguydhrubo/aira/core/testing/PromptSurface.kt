package com.ganguydhrubo.aira.core.testing

import com.ganguydhrubo.aira.core.model.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import java.io.File
import java.security.MessageDigest

/**
 * Golden files of the prompt surface: written out in full (not a digest), so that when reviewing a change the difference can be seen directly.
 * The golden files are in core/src/test/resources/prompt-surface/; to regenerate:
 *   ./gradlew :core:test --tests '*PromptSurface*' -PupdateSnapshots
 */
object PromptSurface {
    private val dir = File(System.getProperty("aira.promptSurfaceDir") ?: "src/test/resources/prompt-surface")
    private val update = System.getProperty("aira.updateSnapshots") == "true"

    fun check(name: String, actual: String) {
        val file = File(dir, "$name.txt")
        if (update) {
            file.parentFile.mkdirs()
            file.writeText(actual)
            return
        }
        if (!file.exists()) fail("There is no golden file ${file.path}; generate it with ./gradlew :core:test --tests '*PromptSurface*' -PupdateSnapshots")
        assertEquals("Prompt surface $name has changed; after confirming the change is intended, regenerate it with -PupdateSnapshots", file.readText(), actual)
    }

    /** One capability combination: the full system prompt, then the tools sent to the model (name + definition digest, the full definition is in tools). */
    fun system(system: String, tools: List<ToolSpec>): String = buildString {
        appendLine(system)
        appendLine()
        appendLine("==== tools (${tools.size}) ====")
        tools.forEach { appendLine("${it.name} #${hash(spec(it))}") }
    }

    /** The whole picture of one request: the full system prompt, then the full definition of each tool in the order sent to the model. */
    fun layer(system: String, tools: List<ToolSpec>): String = buildString {
        appendLine(system)
        appendLine()
        appendLine("==== tools (${tools.size}) ====")
        tools.forEach { append(spec(it)); appendLine() }
    }

    fun tools(all: List<ToolSpec>): String = buildString {
        all.forEach { append(spec(it)); appendLine() }
    }

    private fun spec(t: ToolSpec) = "## ${t.name}\n${t.description}\n${t.parametersJsonSchema}\n"

    /** The prompts of internal roles (criteria, verification, description, locating and so on) in full. */
    fun roles(): String = buildString {
        for (name in ROLES) {
            appendLine("## $name")
            appendLine(role(name))
        }
    }

    private val ROLES = listOf("describe", "intent_gate", "task_stages", "locate", "memory_extract", "route_match", "skill_draft", "app_knowledge", "app_knowledge_input", "verifier", "stop_summary", "notice_triage", "notice_learn")

    private fun role(name: String): String =
        checkNotNull(PromptSurface::class.java.getResourceAsStream("/prompts/roles/$name.md")) { "missing role prompt $name" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }

    /** A group of "label -> text sent to the model" written out one by one. */
    fun entries(items: List<Pair<String, String>>): String = buildString {
        items.forEach { (k, v) -> appendLine("### $k"); appendLine(v) }
    }

    fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }
}
