package com.ganguydhrubo.aira.core.learn.skills

import com.ganguydhrubo.aira.core.learn.knowledge.FrontMatter

/**
 * A SKILL.md shared by someone else becomes a draft awaiting acceptance (#165). It does not go through a model, nor straight into trial: the user must look at it under "Pending" and accept it before it is used.
 * The source is written as an import by the code ([PersonalSkill.SOURCE_IMPORTED]), and the lines used by self-learning are removed; the format, size and sensitive-content checks are the same as for self-learned drafts
 * ([SkillDrafter.validate]). A built-in skill's name cannot be used; when a personal skill with the same name exists it becomes an update draft of it, and which lines changed can be seen before accepting.
 */
object SkillImport {
    sealed interface Result {
        /** The id and draft used when put in the awaiting-acceptance list. */
        data class Ready(val id: String, val skill: PersonalSkill) : Result
        /** Not accepted: [problem] is a [SkillDrafter.validate] code, or `builtin_name`, `draft_pending`. */
        data class Rejected(val problem: String) : Result
    }

    /** Lines meaningful only on this device (source, which run it was learned from, update target); removed when shared, and rewritten by the code on import. */
    private val LOCAL_FIELDS = listOf("updates", "learned_from", "source")

    /** The full text shared out: [LOCAL_FIELDS] removed, the rest as it is. */
    fun shareable(markdown: String): String =
        LOCAL_FIELDS.fold(markdown.replace("\r\n", "\n")) { m, k -> PersonalSkills.withoutField(m, k) }

    fun prepare(
        raw: String, store: PersonalSkills, builtinNames: Set<String>,
        toolNames: Set<String>, scriptTool: String?, runnableScripts: Set<String> = emptySet(),
        id: String, now: Long,
    ): Result {
        if (raw.length > SkillDrafter.MAX_CHARS * 2) return Result.Rejected("too_long")
        val md = PersonalSkills.withField(shareable(SkillDrafter.stripFence(raw)), "source", PersonalSkill.SOURCE_IMPORTED)
        SkillDrafter.validate(md, toolNames, scriptTool, runnableScripts)?.let { return Result.Rejected(it) }
        val name = FrontMatter.parse(md).first["name"] as String
        if (name in builtinNames) return Result.Rejected("builtin_name")
        if (store.pending().any { it.name == name || it.replacesDraftOf == name }) return Result.Rejected("draft_pending")
        val existing = store.get(name)
        return Result.Ready(id, PersonalSkill(
            name = name, markdown = md, status = SkillStatus.pending,
            learnedFrom = null, replacesDraftOf = existing?.name,
            createdAt = now, outcomes = emptyList(),
            baseHash = existing?.let { PersonalSkills.fingerprint(it.markdown) },
            source = PersonalSkill.SOURCE_IMPORTED,
        ))
    }
}
