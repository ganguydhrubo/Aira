package com.ganguydhrubo.aira.task

import android.content.Context
import com.ganguydhrubo.aira.core.model.decision.DecisionModel
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.core.model.ModelSession
import com.ganguydhrubo.aira.settings.DecisionSettings
import com.ganguydhrubo.aira.settings.ModelChoice
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.lightFallbackChain
import com.ganguydhrubo.aira.settings.modelFor
import com.ganguydhrubo.aira.settings.visionFallbackChain
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/**
 * What the task gets from the app: where the model comes from, evaluation hooks, whether the displayed task has screen content right now. One per process, supplied by the app;
 * tests swap out the model source and hooks inside.
 */
class TaskEnvironment {
    /** Virtual screen ID of the displayed task; -1 when there is no task, or no screen has been built yet (built only when a system command, an event tool or the first app open is used). */
    val agentDisplayId = MutableStateFlow(-1)
    /** The displayed task has already opened an app on the virtual screen (a built screen does not count: with only system commands the screen is empty). */
    val agentAppShown = MutableStateFlow(false)
    /** The displayed task is using the built-in browser (picture-in-picture shows the web picture). */
    val webScreenOpen = MutableStateFlow(false)
    /** Picture-in-picture has something to show: an app was opened on the virtual screen, or the built-in browser is in use. A task that built only an empty screen does not count. */
    val previewOpen: Flow<Boolean> = combine(agentAppShown, webScreenOpen) { app, web -> app || web }

    // The ModelSession of the three factories is the conversation this call belongs to (ModelSession.of(conversation id)): models built in the same conversation all get the same one,
    // and a provider that needs a session ID routes by it and reuses the cache

    /** The main model comes from the model configuration in settings; tests can swap in a scripted model. */
    @Volatile var modelFactory: (Context, ModelSession) -> ChatModel? = defaultModelFactory
    /** Light model (listing success criteria, etc.); when empty the main model fills in. When tests swap the main model this is swapped too, so the real model in settings is not called. */
    @Volatile var lightModelFactory: (Context, ModelSession) -> ChatModel? = defaultLightModelFactory
    /** Vision model (looks at screenshots when verifying); empty when settings have no model that can see images. */
    @Volatile var visionModelFactory: (Context, ModelSession) -> ChatModel? = defaultVisionModelFactory
    /** Vision model fallback chain */
    @Volatile var visionFallbackFactory: (Context, ModelSession) -> List<ChatModel> = defaultVisionFallbackFactory
    /** Light model fallback chain */
    @Volatile var lightFallbackFactory: (Context, ModelSession) -> List<ChatModel> = defaultLightFallbackFactory
    /** A separate decision interface that does not take up the main/vision/light roles. Tests can inject it; when the main model is replaced the real decision service is not called implicitly. */
    @Volatile var decisionModelFactory: (Context) -> DecisionModel? = defaultDecisionModelFactory

    fun decisionModel(context: Context): DecisionModel? =
        if (modelFactory !== defaultModelFactory && decisionModelFactory === defaultDecisionModelFactory) null
        else decisionModelFactory(context)

    /**
     * The only model snapshot at task start. The default source is resolved by per-conversation override; tests/evaluation that replace the main model never touch the real ProviderStore,
     * and use only the other factories explicitly injected, so the default factory does not quietly call back the providers in settings.
     */
    fun modelSnapshot(context: Context, session: ModelSession, mainOverride: ModelChoice? = null): TaskModelSnapshot {
        if (modelFactory !== defaultModelFactory) {
            return TaskModelSnapshot(
                main = modelFactory(context, session),
                light = if (lightModelFactory !== defaultLightModelFactory) lightModelFactory(context, session) else null,
                vision = if (visionModelFactory !== defaultVisionModelFactory) visionModelFactory(context, session) else null,
                lightFallbacks = if (lightFallbackFactory !== defaultLightFallbackFactory) lightFallbackFactory(context, session).toList() else emptyList(),
                visionFallbacks = if (visionFallbackFactory !== defaultVisionFallbackFactory) visionFallbackFactory(context, session).toList() else emptyList(),
                routeLightSeparately = true,
                conversationChoice = mainOverride,
            )
        }
        val captured = TaskModelSnapshot.capture(ProviderStore.get(context), session, mainOverride)
        return captured.copy(
            light = if (lightModelFactory !== defaultLightModelFactory) lightModelFactory(context, session) else captured.light,
            vision = if (visionModelFactory !== defaultVisionModelFactory) visionModelFactory(context, session) else captured.vision,
            lightFallbacks = if (lightFallbackFactory !== defaultLightFallbackFactory) lightFallbackFactory(context, session).toList() else captured.lightFallbacks,
            visionFallbacks = if (visionFallbackFactory !== defaultVisionFallbackFactory) visionFallbackFactory(context, session).toList() else captured.visionFallbacks,
        )
    }

    /** Hooks used by the evaluation runner; all defaults in the product. */
    val evalHooks = EvalHooks()

    /** Gives the Application, the one in the process. */
    interface Owner {
        val tasks: TaskEnvironment
    }

    companion object {
        val defaultModelFactory: (Context, ModelSession) -> ChatModel? = { c, s -> ProviderStore.get(c).modelFor(ModelRole.Main, s) }
        val defaultLightModelFactory: (Context, ModelSession) -> ChatModel? = { c, s -> ProviderStore.get(c).modelFor(ModelRole.Light, s) }
        val defaultVisionModelFactory: (Context, ModelSession) -> ChatModel? = { c, s -> ProviderStore.get(c).modelFor(ModelRole.Vision, s) }
        val defaultVisionFallbackFactory: (Context, ModelSession) -> List<ChatModel> = { c, s -> ProviderStore.get(c).visionFallbackChain(s) }
        val defaultLightFallbackFactory: (Context, ModelSession) -> List<ChatModel> = { c, s -> ProviderStore.get(c).lightFallbackChain(s) }
        val defaultDecisionModelFactory: (Context) -> DecisionModel? = { c -> DecisionSettings.get(c).createModel() }

        fun of(context: Context): TaskEnvironment = (context.applicationContext as Owner).tasks
    }
}
