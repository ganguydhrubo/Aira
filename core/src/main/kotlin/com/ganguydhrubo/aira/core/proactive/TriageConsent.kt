package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.model.ChatModel

/** The provider and model the judging will actually use (a light model, not the main model); [providerName] is only for the interface to say which one. */
data class TriageTarget(val providerId: String, val providerName: String, val model: String)

/**
 * Which kind of background model request this is. The length of the reply differs a lot: judging and topic summaries reply with a few short markers; segment, daily, weekly and monthly summaries reply with
 * a dozen lines of a hundred or more characters each ([long]). When the model is built the reply limit is set accordingly; one limit cannot serve all.
 */
enum class ProactiveCall(val long: Boolean) {
    Triage(false), Learn(false), Notes(true), Day(true), Span(true),
}

/** The built model and the provider and model it uses: both come from the same reading of the settings, and before a request is sent consent is checked against this [target]. */
class TargetedModel(val target: TriageTarget, val model: ChatModel)

/** Which model of which provider the user agreed to send notification text to. Only the provider id and model name are recorded, no notification content. */
data class TriageConsent(val providerId: String, val model: String) {
    /** Whether the [target] actually to be used is the one that was agreed to; with no model it does not count. */
    fun covers(target: TriageTarget?): Boolean = target != null && target.providerId == providerId && target.model == model

    companion object {
        fun of(target: TriageTarget) = TriageConsent(target.providerId, target.model)

        /**
         * How consent changes when the main switch moves. Turning off (or being unusable on this version) clears it: turning on again needs confirming again, the last one is not reused.
         * When turned on, the one the user agreed to in the confirmation box ([confirmed] is the provider and model written in the confirmation box) is recorded;
         * when turned on with nothing to confirm (no model configured yet) [current] is kept - after it is configured, it is confirmed on the page.
         */
        fun afterSwitch(on: Boolean, confirmed: TriageTarget?, current: TriageConsent?): TriageConsent? = when {
            !on -> null
            confirmed != null -> of(confirmed)
            else -> current
        }
    }
}

/** Whether background model requests (judging and summarising) can be sent now. */
enum class TriageGate {
    Off,
    /** On, but no model is configured. */
    NoModel,
    /** On, but the provider or model actually to be used differs from the one agreed to: stop, and wait for the user to confirm again. */
    NeedsConsent,
    Ready;

    companion object {
        fun of(on: Boolean, consent: TriageConsent?, target: TriageTarget?): TriageGate = when {
            !on -> Off
            target == null -> NoModel
            consent?.covers(target) != true -> NeedsConsent
            else -> Ready
        }
    }
}
