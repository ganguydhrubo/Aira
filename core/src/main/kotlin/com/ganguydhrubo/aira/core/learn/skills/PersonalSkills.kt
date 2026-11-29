package com.ganguydhrubo.aira.core.learn.skills

/** pending: a draft; trial: accepted but has not yet got anything done with it; active: has got something done with it (see LearnGate); suspended: not working lately. */
@Suppress("EnumEntryName")
enum class SkillStatus { active, pending, suspended, trial }

/**
 * The user's own skills: distilled from tasks that got done and accepted by the user (or drafts waiting to be accepted).
 * [markdown] is the whole SKILL.md (with the header); [replacesDraftOf] is the name of the existing skill an "update" draft points to;
 * [outcomes] are the results of the last few uses (used by the suspension rule).
 */
data class PersonalSkill(
    val name: String,
    val markdown: String,
    val status: SkillStatus,
    val learnedFrom: String?,
    val replacesDraftOf: String?,
    val createdAt: Long,
    val outcomes: List<String>,
    /** The fingerprint of the original text read when the update draft was drafted; before accepting, the original must be read again and checked. */
    val baseHash: String? = null,
    /**
     * Where it came from: [SOURCE_USER] was asked to be written down by the user in a task (`skill_save`); [SOURCE_IMPORTED] was imported from a SKILL.md shared by someone else
     * (see [SkillImport]); null means distilled from a task that got done.
     */
    val source: String? = null,
) {
    val createdByUser: Boolean get() = source == SOURCE_USER
    val imported: Boolean get() = source == SOURCE_IMPORTED

    /** Which stage to return to after being restored from suspension: ones that never got anything done (distilled, or written at the user's request) return to trial, ones that did return to official. */
    fun restoredStatus(): SkillStatus =
        if ((learnedFrom != null || createdByUser || imported) && SkillResult.verified.name !in outcomes) SkillStatus.trial else SkillStatus.active

    companion object {
        const val SOURCE_USER = "user"
        const val SOURCE_IMPORTED = "imported"
    }
}

data class SkillRevision(val id: String, val operation: String, val atMs: Long)

/** Storage of personal skills and drafts awaiting acceptance; persistence is implemented by the app layer. */
interface PersonalSkills {
    /** Accepted ones (in use and suspended), without drafts. */
    fun list(): List<PersonalSkill>
    fun get(name: String): PersonalSkill?
    fun put(s: PersonalSkill)
    fun remove(name: String)
    /** Read-modify-write a skill, exclusive with other writes (so nothing is lost when parallel tasks record results at the same time); [transform] returning null means no change. Returns the changed one. */
    fun update(name: String, transform: (PersonalSkill) -> PersonalSkill?): PersonalSkill?

    fun pending(): List<PersonalSkill>
    /** Drafts awaiting acceptance, by draft id (used when the UI accepts or rejects). */
    fun drafts(): Map<String, PersonalSkill>
    fun putPending(id: String, s: PersonalSkill)
    /** Accept a draft: it becomes an active personal skill (an update draft overwrites [PersonalSkill.replacesDraftOf]); [editedMarkdown] is the full text edited by the user. Draft does not exist -> null. */
    fun approve(id: String, editedMarkdown: String? = null): PersonalSkill?
    fun reject(id: String)
    fun revisions(name: String): List<SkillRevision> = emptyList()
    fun restore(revision: String): Boolean = false

    companion object {
        /** The version number shown to the model: the first 12 characters of the original text's fingerprint (read, then edit, and bring it along when editing; a mismatch means it was changed in between). */
        fun version(markdown: String): String = fingerprint(markdown).take(12)
        fun fingerprint(markdown: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(markdown.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        /** The skill name: lower-case letters, digits and hyphens, and also the directory name. */
        val NAME = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

        /** Changes the `name:` line in the header to [name] (when an update draft is accepted with the full text changed, the header name must match the stored name); returns as is when there is no header. */
        fun withName(markdown: String, name: String): String = withField(markdown, "name", name)

        /** Replaces the [key] line in the header with [value] (adds it if absent); duplicate fields keep only one, and text without a header is returned as is. */
        fun withField(markdown: String, key: String, value: String): String {
            val lines = markdown.replace("\r\n", "\n").split("\n").toMutableList()
            if (lines.firstOrNull()?.trimEnd() != "---") return markdown
            val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" } ?: return markdown
            val matches = (1 until end).filter { isField(lines[it], key) }
            if (matches.isEmpty()) lines.add(end, "$key: $value") else {
                lines[matches.first()] = "$key: $value"
                matches.drop(1).asReversed().forEach(lines::removeAt)
            }
            return lines.joinToString("\n")
        }

        /** Removes all [key] lines in the header; returns as is when there is no header or no such line. */
        fun withoutField(markdown: String, key: String): String {
            val lines = markdown.replace("\r\n", "\n").split("\n").toMutableList()
            if (lines.firstOrNull()?.trimEnd() != "---") return markdown
            val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" } ?: return markdown
            val matches = (1 until end).filter { isField(lines[it], key) }
            if (matches.isEmpty()) return markdown
            matches.asReversed().forEach(lines::removeAt)
            return lines.joinToString("\n")
        }

        /** Accepts whitespace on both sides of the key name, like FrontMatter. */
        private fun isField(line: String, key: String): Boolean {
            val colon = line.indexOf(':')
            return colon > 0 && line.substring(0, colon).trim() == key
        }
    }
}
