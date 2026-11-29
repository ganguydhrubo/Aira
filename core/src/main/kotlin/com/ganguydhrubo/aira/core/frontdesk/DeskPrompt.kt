package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.prompt.PersonaPrompt
import com.ganguydhrubo.aira.core.prompt.Prompts

/**
 * The persona used by the front desk, the same set as for background tasks: [assistant] is the assistant's name (default Aira), [layer] is the assembled persona layer
 * ([PersonaPrompt.layer], null when no persona is chosen or all are default).
 */
data class DeskPersona(val assistant: String = PersonaPrompt.DEFAULT_NICKNAME, val layer: String? = null)

/**
 * The front desk's system prompts: one for talking with the user in person, one for speaking for the owner on the phone.
 * For spoken scenarios (voice calls, phone) [LlmBrain.SPOKEN_STYLE] is added at the very front;
 * the phone version fills in the task brief and call rules for this call as they are, and keeps them verbatim even if they contain {{...}}.
 */
object DeskPrompt {
    /**
     * The front desk prompt for talking with the user in person; when [spoken] is true, it asks for the reply to be written the way it would be read aloud. Layering is the same as for background tasks:
     * role description (the name goes in the first sentence) -> the note for when the name was changed (`persona/renamed.md`) -> persona layer.
     * The same persona gives byte-for-byte the same text; with the default persona there are no latter two layers.
     */
    fun user(spoken: Boolean, persona: DeskPersona = DeskPersona()): String {
        // The name falls outside the persona fence, so it is cleaned again here, without relying on the caller having cleaned it
        val name = PersonaPrompt.nickname(persona.assistant)
        val body = listOfNotNull(
            Prompts.fill(Prompts.role("front_desk"), mapOf("assistant" to name)),
            if (name == PersonaPrompt.DEFAULT_NICKNAME) null else Prompts.fill(Prompts.read("persona/renamed.md"), mapOf("assistant" to name)),
            persona.layer,
        ).joinToString("\n\n")
        return if (spoken) LlmBrain.SPOKEN_STYLE + "\n\n" + body else body
    }

    /** The front desk prompt on the phone: [brief] is the task brief for this call, [policy] is the call rules, both filled in verbatim. */
    fun phone(brief: String, policy: String): String =
        LlmBrain.SPOKEN_STYLE + "\n\n" +
            Prompts.fill(Prompts.role("front_desk_phone"), mapOf("brief" to brief, "policy" to policy))
}
