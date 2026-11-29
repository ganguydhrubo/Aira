package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.learn.knowledge.KNOWLEDGE_KINDS
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeIndex
import com.ganguydhrubo.aira.core.learn.knowledge.PERSONAL_KIND
import com.ganguydhrubo.aira.core.learn.knowledge.RECOMMEND_MIN_SCORE
import com.ganguydhrubo.aira.core.learn.knowledge.SKILL_KINDS
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.knowledge.GuideInfo
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.ganguydhrubo.aira.core.tool.Verb

internal const val SKILL_INDEX_HEADER = "All skills you have, one line each (when one fits this task, read its full text with skill_read before acting on it):"
internal const val KNOWLEDGE_INDEX_HEADER = "App and website knowledge you can refer to (read the full text with knowledge_read when needed):"
private const val RECOMMEND_COUNT = 3

/**
 * The index at the start of a task (written once in the opening context and not changed midway):
 * App/site knowledge is retrieved by the task text, in the original way (taking the top 3 together with skills and keeping only knowledge);
 * skills are not picked but all listed -- built-in first and personal skills after, each sorted by name, one line per entry (id, display name, description),
 * whether to use one and which is judged by the model from the description, and when needed it reads the full text itself with skill_read.
 */
internal object GuideRecommender {
    fun id(info: GuideInfo) = "${info.kind}:${info.name}"
    fun line(info: GuideInfo) = "- ${id(info)}(${info.display}):${info.description}"

    /** Knowledge and skills are each listed under their own heading; null if there is neither. Personal skills count only when in use or on trial (see [GuideCatalog.items]). */
    fun index(catalog: GuideCatalog, task: String): String? {
        val knowledge = catalog.find(task, limit = RECOMMEND_COUNT, minScore = RECOMMEND_MIN_SCORE).filter { it.kind in KNOWLEDGE_KINDS }
        val skills = catalog.items.filter { it.kind in SKILL_KINDS }.sortedWith(compareBy({ it.kind != KnowledgeIndex.SKILL }, { it.name }))
        return listOf(KNOWLEDGE_INDEX_HEADER to knowledge, SKILL_INDEX_HEADER to skills).filter { it.second.isNotEmpty() }
            .takeIf { it.isNotEmpty() }
            ?.joinToString("\n") { (header, items) -> header + "\n" + items.joinToString("\n", transform = ::line) }
    }

    /** The skill name given when skill_read successfully read a personal skill. */
    fun viewedPersonal(verb: Verb?, content: JsonObject): String? {
        if (verb != Verb.SkillRead || content["ok"] != JsonPrimitive(true)) return null
        if ((content["kind"] as? JsonPrimitive)?.contentOrNull != PERSONAL_KIND) return null
        return (content["name"] as? JsonPrimitive)?.contentOrNull
    }
}
