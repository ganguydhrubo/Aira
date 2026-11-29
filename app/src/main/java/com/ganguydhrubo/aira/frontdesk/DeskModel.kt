package com.ganguydhrubo.aira.frontdesk

import android.content.Context
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.core.model.ModelSession
import com.ganguydhrubo.aira.settings.ModelChoice
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.modelFor
import com.ganguydhrubo.aira.voice.model.ThinkModel
import com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment

/**
 * The thinking model used by the front desk (chat and calls): taken as the light/main model chosen in "call mode"; if the light model is chosen but not configured it falls back to the main model.
 * If neither is configured it returns null, and the entry point guides the user to settings first, not failing silently.
 */
fun deskModel(
    context: Context,
    session: ModelSession = ModelSession.fresh(),
    mainOverride: ModelChoice? = null,
): ChatModel? {
    val think = VoiceModelEnvironment.get(context).catalog.state.value.selections.think
    val store = ProviderStore.get(context)
    return when (think) {
        ThinkModel.Light -> store.modelFor(ModelRole.Light, session, mainOverride) ?: store.modelFor(ModelRole.Main, session, mainOverride)
        ThinkModel.Main -> store.modelFor(ModelRole.Main, session, mainOverride)
    }
}
