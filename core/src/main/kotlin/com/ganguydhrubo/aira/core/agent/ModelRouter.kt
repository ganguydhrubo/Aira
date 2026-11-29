package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.tool.Verb

/** The situation of the previous step looked at when deciding which model to use for the next step. */
data class StepContext(
    val step: Int,
    val lastOk: Boolean,
    val lastHadGuard: Boolean,
    /** Whether the screen changed after the previous step; null for reads and the like that do not report. */
    val lastChanged: Boolean?,
    /** Replay handed back, batch stopped, check sent back, takeover or follow-up resumed. */
    val lastWasRecovery: Boolean,
    val sameAppAsLast: Boolean,
    /** The context to be sent has a screenshot; a light model that does not view images cannot take it. */
    val hasImages: Boolean = false,
    /** After the previous model reply the user spoke again (an interjection): the goal must be understood again, and this step goes to the main model. */
    val userSpoke: Boolean = false,
)

/**
 * The split of the experimental switch lightSteps: simple steps go to the light model, the rest to the main model.
 * When no light model is configured or it does not support tool calls, the main model is always used. After a step with an error, a guard hint or an unchanged screen, the next [TROUBLE_STEPS] steps are forced to the main model.
 * The step right after the user interjected ([StepContext.userSpoke]) also goes to the main model.
 *
 * The light side keeps the multi-level fallback (Light Waterfall Chain): when the current light model is unavailable it switches to the next in turn, and only when all are used up does it fall back to the main model.
 * Both the main model and the light model may be a model group ([ModelPool]); [pick] returns the pool itself, and the pool then picks by member and switches member on failure.
 */
class ModelRouter(
    private val main: ChatModel,
    private val light: ChatModel?,
    private val fallbacks: List<ChatModel> = emptyList(),
) {
    private val mainPool: ModelPool = main.asPool()
    /** The light side fallback chain; each level may be a single model or a model group. */
    private val lightChain: List<ChatModel> = listOfNotNull(light) + fallbacks
    private val lightPools: List<ModelPool> = lightChain.map { it.asPool() }
    private var lightIndex = 0
    private var forcedMain = 0
    private var disabled = false

    /** The currently active light model (may be a group). */
    val currentLight: ChatModel? get() = lightChain.getOrNull(lightIndex)
    private val currentPool: ModelPool? get() = lightPools.getOrNull(lightIndex)

    /** Whether the light model can take phone steps; when it cannot, lightSteps has no effect. One member supporting tools in a group is enough, and for each concrete step it is then filtered by need. */
    val active: Boolean get() = !disabled && currentPool?.members?.any { it.model.capabilities.toolCalls } == true

    /**
     * The light model hit an error where retrying is useless (key, quota, model name, bad request):
     * if there is a fallback light model, switch to the next fallback; otherwise the rest uses the main model.
     */
    fun disable() {
        if (!switchToNextLight()) {
            disabled = true
        }
    }

    /** Try switching to the next light fallback model; returns true on success and false when there are no more fallbacks */
    fun switchToNextLight(): Boolean {
        if (lightIndex + 1 < lightChain.size) {
            lightIndex++
            return true
        }
        disabled = true
        return false
    }

    fun pick(ctx: StepContext): ChatModel {
        if (!ctx.lastOk || ctx.lastHadGuard || ctx.lastChanged == false) noteTrouble()
        if (forcedMain > 0) {
            forcedMain--
            return main
        }
        val l = currentLight?.takeIf { active } ?: return main
        val simple = ctx.step > 1 && !ctx.lastWasRecovery && !ctx.userSpoke && ctx.sameAppAsLast && (!ctx.hasImages || l.capabilities.vision)
        return if (simple) l else main
    }

    /** Something happened (including a light model call failing, and a reply being rerouted to the main model): the next [TROUBLE_STEPS] steps use the main model. */
    fun noteTrouble() { forcedMain = TROUBLE_STEPS }

    /** Whether this model is a member of the light side (including fallbacks) (not by object equality: it must be recognised even when a member in a group was replaced); the light pool itself counts too. */
    fun isLight(m: ChatModel): Boolean = lightChain.any { it === m } || lightPools.any { it.owns(m) }

    /** Which model group this member belongs to; null for a single model. It also counts when the group itself is passed in as a member. */
    fun groupOf(m: ChatModel): String? {
        val pool = if (isLight(m)) {
            lightChain.firstOrNull { it === m }?.asPool() ?: lightPools.firstOrNull { it.owns(m) }
        } else {
            mainPool.takeIf { it === m || it.owns(m) }
        }
        return pool?.groupName
    }

    companion object {
        const val TROUBLE_STEPS = 2
        /** When the light model gives these calls (and do_steps) they are not executed and this step asks the main model instead: giving up, confirming, takeover, asking, sandbox commands and root commands are all decided by the main model. */
        private val MAIN_ONLY_VERBS = setOf(Verb.EndNotDone, Verb.RequestConfirmation, Verb.HandToUser, Verb.AskUser, Verb.HandleObstacle,
            Verb.PhoneRun, Verb.Collect, Verb.PhoneFind, Verb.PhoneDialog, Verb.PhoneGesture, Verb.PhoneCommand,
            // What runs as root is a command the model wrote, and like phone_system_command only the main model may write it
            Verb.RootCommand) +
            // What runs in the sandbox is a command the model wrote: only the main model may write it
            setOf(Verb.RunCommand, Verb.RunBundledScript, Verb.ReadFile, Verb.WriteFile, Verb.SearchFiles, Verb.ShareFile, Verb.ViewImage, Verb.ListFolderFiles)
        /** Calls that only the main model can give ([name] is the tool name, [verb] is the action it does). */
        fun mainOnly(name: String, verb: Verb?): Boolean = name == DO_STEPS_TOOL || verb in MAIN_ONLY_VERBS

        /** The step after these actions counts as a recovery (after waiting for the user). */
        internal val RECOVERY_VERBS = setOf(Verb.HandToUser, Verb.AskUser, Verb.RequestConfirmation)
        /** These actions change the foreground App or web page (open a URL, switch tab); the step after does not count as the same place. */
        internal val APP_SWITCH_VERBS = setOf(Verb.LaunchApp, Verb.OpenLink, Verb.ShareText, Verb.ShowAlarms, Verb.AddCalendarEvent, Verb.Navigate, Verb.Tabs)
    }
}

/** Used by AgentLoop: records the situation of each step and assembles the [StepContext] of the next step. */
internal class StepTrack {
    private var ok = true
    private var guard = false
    private var changed: Boolean? = null
    private var recovery = false
    private var app: String? = null
    private var appBefore: String? = null
    private var switched = false

    fun context(step: Int, hasImages: Boolean) =
        StepContext(step, ok, guard, changed, recovery, !switched && app != null && app == appBefore, hasImages)

    /** [app] null means this step's result did not report a foreground App, and the earlier one is kept. */
    /** Just recovered from a situation like replay handing back or a batch stopping: the next step counts as a recovery step. Call it after [after]. */
    fun markRecovery() { recovery = true }

    fun after(verb: Verb?, ok: Boolean, guard: Boolean, changed: Boolean?, recovery: Boolean, app: String?) {
        this.ok = ok
        this.guard = guard
        this.changed = changed
        this.recovery = recovery || verb in ModelRouter.RECOVERY_VERBS
        appBefore = this.app
        if (app != null) this.app = app
        switched = verb in ModelRouter.APP_SWITCH_VERBS
    }
}
