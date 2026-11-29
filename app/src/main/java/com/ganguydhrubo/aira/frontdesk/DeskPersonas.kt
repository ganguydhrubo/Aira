package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.core.frontdesk.DeskPersona
import com.ganguydhrubo.aira.core.prompt.PersonaPrompt
import com.ganguydhrubo.aira.settings.FeatureFlags

/**
 * The persona the front desk uses now, taken the same way as for background tasks (see RunPrepStages): the one in use selected in settings, the same for all conversations;
 * when the persona feature is off or none is selected it is the default name with no persona layer. Taken once per chat turn and once each time a call connects.
 */
fun deskPersona(app: AiraApp): DeskPersona {
    val persona = if (FeatureFlags.get(app).persona()) app.personas.active() else null
    val assistant = PersonaPrompt.nickname(persona?.nickname)
    return DeskPersona(assistant, persona?.let { PersonaPrompt.layer(it.name, it.prompt, it.style, assistant) })
}
