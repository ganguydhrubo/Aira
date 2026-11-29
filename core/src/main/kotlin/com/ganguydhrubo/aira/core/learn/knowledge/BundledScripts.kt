package com.ganguydhrubo.aira.core.learn.knowledge

/** Whether a script in a knowledge or skill directory can run right now; when it cannot, [reason] gives the reason. */
data class ScriptState(val file: String, val runnable: Boolean, val reason: String?)

/** The capability that can run bundled scripts hands them to knowledge_read, skill_read and the reference-material note. */
interface BundledScripts {
    /** This task provides a tool for running scripts (the runtime may still be getting ready). */
    fun offered(): Boolean

    /** When the runtime is ready right now, first checks the skill directory against the packaged copy and returns true; false when not ready. */
    suspend fun ready(): Boolean

    /** The scripts listed in the manifest under [skillDir], and whether each can run right now. */
    fun scripts(skillDir: String): List<ScriptState>
}
