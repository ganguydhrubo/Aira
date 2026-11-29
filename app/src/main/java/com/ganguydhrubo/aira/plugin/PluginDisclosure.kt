package com.ganguydhrubo.aira.plugin

/**
 * The disclosure shown to the user before installing a plugin: which tools it will get (name -> risk level) and whether it rewrites the system prompt.
 * Plugin scripts run inside the App process, and the UI uses this disclosure to tell the user honestly that it can read conversations, memory and model keys.
 */
data class PluginDisclosure(val tools: List<Pair<String, String>>, val rewritesPrompt: Boolean)

fun PluginManifest.disclosure(): PluginDisclosure = PluginDisclosure(
    tools = tools.map { it.name to (it.risk ?: "read") },
    rewritesPrompt = promptTransform != null,
)

/** The plugin's default prompt rules (persona.conf): all comments, which amounts to not changing the prompt; "Restore default" writes this back. */
val DEFAULT_PERSONA_CONF: String = """
    # Prompt rewrite configuration. Takes effect from the next task after editing.
    # prefix / suffix: wrap the whole system prompt (one line each)
    # replace: one rule per line, in the form  old text=>new text  (literal match, not a regex)
    # Put [model name fragment] at the start of a line to apply it only to that model, for example [claude]prefix=...
    #
    # Example: give the conclusion first
    # prefix=Give the conclusion first, then the reasons. If something is uncertain, say so plainly and do not hedge.
    #
    # Example: remove a fixed phrase
    # replace=You are Aira, the user's personal assistant on their phone.=>You are Aira.
    #
    # Example: append a rule
    # suffix=Keep answers within three sentences unless the user wants details.
""".trimIndent()
