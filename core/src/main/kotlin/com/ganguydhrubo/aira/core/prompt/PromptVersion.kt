package com.ganguydhrubo.aira.core.prompt

import com.ganguydhrubo.aira.core.model.ToolSpec
import java.security.MessageDigest

/** Version of this task's prompt: a digest of the system prompt plus tool definitions, written into the run record; used to tell prompt versions apart when comparing evaluations. */
object PromptVersion {
    fun of(system: String, tools: List<ToolSpec>): String {
        val text = system + tools.joinToString("") { "\n\n" + it.name + "\n" + it.description + "\n" + it.parametersJsonSchema }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }
    }
}
