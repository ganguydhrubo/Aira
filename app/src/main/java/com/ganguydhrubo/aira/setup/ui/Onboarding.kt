package com.ganguydhrubo.aira.setup.ui

import android.content.Context
import com.ganguydhrubo.aira.settings.ui.models.edit

/** The three first-run steps. */
enum class OnboardingStep { Welcome, Model, Phone }

/**
 * Which steps to take on first open (a pure function, easy to test). Like the phone guide, it goes by "has it been seen", and does not pop up every time:
 * - Welcome and model setup: only when there is no main model yet and no model was set up in the onboarding flow. Those who already set up a model (including old users) skip it.
 * - Phone operation: when the system is new enough, phone operation is not ready yet and the guide has not been seen.
 */
object Onboarding {
    data class Inputs(
        val hasMainModel: Boolean,
        val modelSetupDone: Boolean,
        /** The system is new enough and phone operation is not ready yet. */
        val phoneNeeded: Boolean,
        val phoneGuideSeen: Boolean,
    )

    fun start(i: Inputs): OnboardingStep? = when {
        !i.hasMainModel && !i.modelSetupDone -> OnboardingStep.Welcome
        i.phoneNeeded && !i.phoneGuideSeen -> OnboardingStep.Phone
        else -> null
    }

    /** The next step after [step] is done; null when there is none (go into the chat). */
    fun next(step: OnboardingStep, i: Inputs): OnboardingStep? = when (step) {
        OnboardingStep.Welcome -> OnboardingStep.Model
        OnboardingStep.Model -> if (i.phoneNeeded && !i.phoneGuideSeen) OnboardingStep.Phone else null
        OnboardingStep.Phone -> null
    }

    /** Bottom pager dots: which of the three steps this is. */
    fun dot(step: OnboardingStep): Int = step.ordinal
    const val DOTS = 3
}

/** Whether "set up a model" is done in the onboarding flow; stored on this device. */
class OnboardingState(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun modelSetupDone(): Boolean = prefs.getBoolean(MODEL_DONE, false)

    fun markModelSetupDone() {
        prefs.edit().putBoolean(MODEL_DONE, true).apply()
    }

    private companion object {
        const val PREFS = "onboarding"
        const val MODEL_DONE = "model_setup_done"
    }
}
