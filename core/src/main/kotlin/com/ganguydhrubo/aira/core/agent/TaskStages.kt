package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeEntry
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.screen.observation.PlaceKind
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Ordinal of the work in progress. This is deliberately independent of completion evidence. */
data class TaskStage(val number: Int, val total: Int, val label: String, val detail: String) {
    val ordinal get() = "$number/$total"
    val compact get() = "$ordinal $label".takeIf { label.isNotBlank() && it.length <= MAX_COMPACT_CHARS } ?: ordinal

    companion object {
        /** Room for the ordinal plus a short English action label such as "Check tickets" on the task chip. */
        const val MAX_COMPACT_CHARS = 20
    }
}

private data class Stage(val label: String, val detail: String, val pkg: String? = null)

class TaskStages(private val changed: () -> Unit = {}) {
    @Volatile var current: TaskStage? = null
        private set
    private var plan = emptyList<Stage>()
    private var appNames = emptyMap<String, App>()
    private var explicit = false
    private var attempted = false

    internal fun prepare(words: String, installed: List<Pair<String, String>>, knowledge: List<KnowledgeEntry>) {
        attempted = false
        appNames = stageAppNames(installed, knowledge)
        plan = orderedApps(words, appNames)
        explicit = plan.isNotEmpty()
        if (explicit) publish(1) else if (current != null) {
            current = null
            changed()
        }
    }

    /** Only an ambiguous, tool-using task needs the extra, bounded, tool-free request. */
    internal suspend fun planIfNeeded(words: String, model: ChatModel) {
        if (explicit || attempted || words.isBlank()) return
        attempted = true
        val raw = try {
            withTimeoutOrNull(6_000) {
                val message = Message(Role.User, listOf(Part.Text(words)), Author.User)
                model.complete(Prompts.role("task_stages"), listOf(message), emptyList())
                    .parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return
        val json = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        if (json.length > 4096) return
        val rows = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonArray ?: return
        if (rows.size !in 1..9) return
        val stages = rows.map {
            val row = it as? JsonObject ?: return
            val title = (row["goal"] as? JsonPrimitive)?.takeIf { v -> v.isString }?.content?.trim()
                ?.takeIf { v -> v.length in 1..64 && v.none(Char::isISOControl) } ?: return
            val label = (row["label"] as? JsonPrimitive)?.content.orEmpty()
            // Only reviewed generic labels enter the collapsed, publicly visible notification.
            val app = (row["app"] as? JsonPrimitive)?.takeIf { v -> v.isString }?.content?.trim()?.lowercase()
            Stage(label.takeIf { v -> v in actionLabels }.orEmpty(), title, appNames[app]?.pkg)
        }
        plan = stages
        publish(1)
    }

    internal fun hint(): String? {
        val stage = current ?: return null
        if (explicit || plan.size == 1 || stage.number == plan.size) return null
        val next = stage.number + 1
        return Feedback.format("stage_hint", "number" to stage.number, "current" to JsonPrimitive(stage.detail),
            "next" to next, "goal" to JsonPrimitive(plan[next - 1].detail))
    }

    internal fun reported(number: Int) {
        if (!explicit && number == (current?.number ?: return) + 1 && number <= plan.size) publish(number)
    }

    /** Only the task's own successful screen action reaches the next app stage. */
    internal fun action(verb: Verb?, args: JsonObject, result: ToolExecution) {
        val number = current?.number ?: return
        val nextApp = plan.getOrNull(number)?.pkg ?: return
        val currentApp = plan[number - 1].pkg ?: return
        if (nextApp == currentApp || result.content["ok"] != JsonPrimitive(true)) return
        val place = result.place
        val pkg = when {
            place != null -> place.takeIf { it.kind == PlaceKind.App }?.name
            verb == Verb.LaunchApp -> (args["package"] as? JsonPrimitive)?.content
            else -> null
        } ?: return
        if (pkg == nextApp) publish(number + 1)
    }

    private fun publish(number: Int) {
        val entry = plan[number - 1]
        current = TaskStage(number, plan.size, entry.label, entry.detail)
        changed()
    }
}

private val actionLabels = setOf("Tickets", "Book", "Refund", "Find", "Check", "Compare", "Save", "Plan", "Summarize")

private data class App(val pkg: String, val name: String, val label: String, val aliases: List<String> = emptyList())
private val commonApps = emptyList<App>()
private val ambiguousOrder = Regex("\\bor\\b|\\bif\\b|\\bany\\s+(?:one|order)\\b|\\bdon'?t\\b|\\bdo\\s+not\\b|\\bbefore\\b|\\bearlier\\b", RegexOption.IGNORE_CASE)
private val appPrefix = Regex("(?:\\b(?:in|on|open|then|use|launch|start|first|next|finally|go\\s+to|switch\\s+to|back\\s+to|order\\s+is)\\s+)\\s*$", RegexOption.IGNORE_CASE)
private val listSeparator = Regex("\\s*(?:\u2192|->|,|\\bthen\\b|\\band\\s+then\\b|\\bafter\\s+that\\b|\\bnext\\b)\\s*", RegexOption.IGNORE_CASE)

// "Tickets on Maps, then Notes for hotels" names each app at the head of its own clause.
private val clauseBoundary = Regex("""[,;.!:\u2192]\s*$""")
private val choiceQuestion = Regex("""^\s*(?:in|among|of)?\s*(?:which(?:\s+one)?|pick\s+one|choose\s+one|either\s+one)\b""", RegexOption.IGNORE_CASE)

private fun stageAppNames(installed: List<Pair<String, String>>, known: List<KnowledgeEntry>): Map<String, App> {
    val installedNames = installed.toMap()
    val apps = commonApps + installed.map { (pkg, name) -> App(pkg, name, name) } +
        known.flatMap { entry -> entry.packages.map { App(it, entry.display, entry.display) } }
    val names = mutableMapOf<String, App>()
    for (app in apps.distinctBy { it.pkg }) {
        val aliases = known.filter { app.pkg in it.packages }.flatMap { entry ->
            (entry.aliases + entry.display).filter { (entry.packageAliases[it] ?: entry.packages.first()) == app.pkg }
        }
        for (name in app.aliases + app.name + installedNames[app.pkg].orEmpty() + aliases) {
            if (name.length >= 2) names.putIfAbsent(name.lowercase(), app)
        }
    }
    return names
}

private fun orderedApps(words: String, names: Map<String, App>): List<Stage> {
    if (words.isBlank() || ambiguousOrder.containsMatchIn(words)) return emptyList()
    val present = names.keys.filter { words.contains(it, ignoreCase = true) }
    if (present.isEmpty()) return emptyList()
    val pattern = present.sortedByDescending { it.length }.joinToString("|") { name ->
        val start = if (name.first().code < 128 && name.first().isLetterOrDigit()) "(?<![A-Za-z0-9])" else ""
        val end = if (name.last().code < 128 && name.last().isLetterOrDigit()) "(?![A-Za-z0-9])" else ""
        start + Regex.escape(name) + end
    }
    val mentions = Regex(pattern, RegexOption.IGNORE_CASE).findAll(words).toList()
    if (mentions.size < 2 || choiceQuestion.containsMatchIn(words.substring(mentions.last().range.last + 1))) return emptyList()
    val namesOnly = words.trim().split(Regex("""\s+""")).all { it.lowercase() in names }
    val targets = mutableListOf<MatchResult>()
    // Inspect the actual text before each name. Adjacent words can be a verb ("Maps search")
    // or the object of a search ("top five notes") even when they also name installed apps.
    for ((i, match) in mentions.withIndex()) {
        val gap = words.substring(if (i == 0) 0 else mentions[i - 1].range.last + 1, match.range.first)
        if (i > 0 && gap.trim().equals("or", ignoreCase = true)) return emptyList()
        val startsClause = if (listSeparator.matches(gap)) targets.lastOrNull() == mentions.getOrNull(i - 1)
            else clauseBoundary.containsMatchIn(gap)
        if (namesOnly || (i == 0 && gap.isBlank()) || appPrefix.containsMatchIn(gap) || startsClause) targets += match
    }
    val result = mutableListOf<Stage>()
    for ((i, match) in targets.withIndex()) {
        val app = names.getValue(match.value.lowercase())
        if (result.lastOrNull()?.pkg == app.pkg) continue
        val clause = words.substring(match.range.last + 1, targets.getOrNull(i + 1)?.range?.first ?: words.length)
        val label = app.label
        val detail = if (label != app.label) "${app.name} · $label" else app.name
        result += Stage(label, detail, app.pkg)
    }
    return result.takeIf { it.size >= 2 }.orEmpty()
}
