package com.ganguydhrubo.aira.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Switches for "Memory and skills": [useMemory] master switch (off = no retrieval, no injection, no extraction, no memory tools);
 * [autoRemember] "Automatically remember what I said"; [learnSkills] "Learn skills from tasks that worked" (default on, and learned skills are used only after the user accepts them).
 */
data class MemorySwitches(
    val useMemory: Boolean = true,
    val autoRemember: Boolean = true,
    val learnSkills: Boolean = true,
    /** When a task ends, automatically record a cross-session summary for retrieval in the next similar task; when off, neither recording nor the retrieval tool is provided. */
    val rememberTasks: Boolean = true,
    /**
     * "Let Aira summarise and remember": when the user asks it to remember, specific values in the content that the user did not say themselves (summarised or inferred by Aira) are also saved,
     * with the source marked as summarised by Aira. Default off: only what the user said is remembered, nothing else is taken.
     */
    val inferMemories: Boolean = false,
) {
    val taskMemoryEnabled: Boolean get() = useMemory && rememberTasks
}

/**
 * The switches are stored as a small JSON file; if unreadable, defaults are used.
 * Files saved by old versions have no [LEARN_DEFAULT_APPLIED]: back then "learn skills" was off by default, so on reading it is upgraded to on once; after that, saving always carries it, and if the user turns it off manually it stays off.
 */
class MemorySettings(private val file: File) {
    private val _switches = MutableStateFlow(read())
    val switches: StateFlow<MemorySwitches> = _switches.asStateFlow()

    @Synchronized fun update(transform: (MemorySwitches) -> MemorySwitches) {
        val next = transform(_switches.value)
        file.parentFile?.mkdirs()
        file.writeText(buildJsonObject {
            put("useMemory", next.useMemory); put("autoRemember", next.autoRemember); put("learnSkills", next.learnSkills)
            put("rememberTasks", next.rememberTasks); put("inferMemories", next.inferMemories)
            put(LEARN_DEFAULT_APPLIED, true)
        }.toString())
        _switches.value = next
    }

    private fun read(): MemorySwitches {
        val o = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull() ?: return MemorySwitches()
        fun b(k: String, d: Boolean) = (o[k] as? JsonPrimitive)?.booleanOrNull ?: d
        val def = MemorySwitches()
        val upgraded = b(LEARN_DEFAULT_APPLIED, false)
        return MemorySwitches(b("useMemory", def.useMemory), b("autoRemember", def.autoRemember),
            if (upgraded) b("learnSkills", def.learnSkills) else def.learnSkills,
            b("rememberTasks", def.rememberTasks), b("inferMemories", def.inferMemories))
    }

    private companion object {
        const val LEARN_DEFAULT_APPLIED = "learnDefaultApplied"
    }
}
