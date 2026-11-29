package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.capability.Capability
import com.ganguydhrubo.aira.core.capability.CapabilityKey
import com.ganguydhrubo.aira.core.capability.CapabilityStatus
import com.ganguydhrubo.aira.core.capability.Paced
import com.ganguydhrubo.aira.core.screen.uistate.DwellStop
import com.ganguydhrubo.aira.core.screen.uistate.IdleScroll
import com.ganguydhrubo.aira.core.screen.uistate.PlacePace
import com.ganguydhrubo.aira.core.screen.uistate.dwellStopped
import com.ganguydhrubo.aira.core.capability.PromptEnv
import com.ganguydhrubo.aira.core.screen.uistate.Surface
import com.ganguydhrubo.aira.core.screen.observation.Look
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.ArgError
import com.ganguydhrubo.aira.core.tool.PACKAGE_NAME_RE
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.screen.uistate.EffectKind
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.sessions
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Phone: the phone's set of screen tools, opening apps and links.
 * [pacing] is the pacing of stepping through an app (see [AppPacing]): the dwell is made up before screen-changing actions, and apps that limit browsing speed have a screen cap;
 * [appTempo] gives this app's actual tempo by package name ([AppTempo]), [appCapped] says which apps limit browsing speed (screens counted, subject to the cap);
 * when [idle] is given a few gentle scrolls are made during the dwell on a new screen (see [IdleScroll]).
 */
internal class PhoneCapability(
    val screen: ScreenPort,
    /** Speed-up switch deepLinks: provides the tool for opening links. */
    val deepLinks: Boolean,
    pacing: AppPacing = AppPacing.Off,
    appTempo: (String) -> AppTempo = { AppTempo.NORMAL },
    appCapped: (String) -> Boolean = { false },
    idle: IdleScroll? = null,
    val smsLogin: com.ganguydhrubo.aira.core.cap.phone.sms.SmsLoginPort? = null,
) : Capability {
    val dwell = AppDwell(pacing, appTempo, appCapped, idle)

    override val id = PHONE
    private val tools = PhoneGroup.tools

    override val folds = true

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = tools

    override val family = PHONE_FAMILY

    override val surface = Surface(PHONE_FAMILY, screen, declaredTarget = { app ->
        if (!PACKAGE_NAME_RE.matches(app)) throw ArgError("app", "must be an Android package name")
        app
    }, targetNote = "the exact package name of the app")

    /**
     * The phone section follows the tools that open and list apps; it is not given while the phone group is collapsed.
     * The app access rules are appended only when the user has disabled apps (or the setting cannot be read): with an empty list phone tools are not refused because of it, and the model does not need this section.
     */
    override fun sections(env: PromptEnv): List<String> {
        if (!env.isOpen(id) || tools.none { it.verb in SECTION_VERBS && it.name in env.offered }) return emptyList()
        val access = screen.appAccess.current()
        return listOfNotNull(
            env.gate(Prompts.capability(PHONE)),
            Prompts.capability(APP_ACCESS).takeIf { !access.available || access.blocked.isNotEmpty() },
        )
    }

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
        dwell.onIdleScroll = { ctx.sessions[id]?.movedByAira() }
    }

    /** The user answered: the screen count of apps that limit browsing speed is counted again (the user agreed to keep looking). */
    override fun onUserAnswered(ctx: ToolContext) = dwell.userAnswered()

    /** After an outward action in an app succeeds, this app no longer gets a screen cap (bulk contacting and applying go on until the app's own limit). */
    override fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) = dwell.outwardEnd(site, done)

    /**
     * Stays by the in-app pacing before screen-changing actions: which app it is in now and how many characters this screen has are computed from the screen the model read most recently.
     * Actions that change screens within an app (tap, swipe, back, key press, gesture) are not done in an app that limits browsing speed once the screen cap is reached, and page_limit is reported; typing, clearing, scrolling,
     * turning a wheel, opening another app and the outward action itself are not blocked. When the next action is not done by position on the screen (back, key press, scroll by direction), a few gentle scrolls can be made during the dwell.
     */
    override suspend fun beforeWrite(ctx: ToolContext, verb: Verb?, outward: Boolean): Paced {
        if (!dwell.paced) return Paced.NONE
        val shown = ctx.sessions[id]?.lastSnapshot
        return try {
            val d = dwell.before(shown?.packageName, shown?.let(::textChars) ?: 0, gate = !outward && verb in BROWSES,
                port = screen.takeIf { verb in IDLE_BEFORE })
            Paced(d.waitMs, d.idleScrolls)
        } catch (e: DwellStop) {
            Paced(stop = dwellStopped(e))
        }
    }

    /** After an action: a big UI change or a change of app counts as reaching a new screen (scrolling down to read the rest of the same page does not count toward the screen count). */
    override fun afterWrite(ctx: ToolContext, verb: Verb?, result: JsonObject) {
        if (!dwell.paced) return
        val effect = result["effect"] as? JsonObject
        val kind = EffectKind.of((effect?.get("kind") as? JsonPrimitive)?.contentOrNull)
        val newScreen = kind == EffectKind.Done || kind == EffectKind.PlaceChanged
        val app = (effect?.get("to") as? JsonPrimitive)?.contentOrNull ?: ctx.sessions[id]?.lastSnapshot?.packageName
        dwell.after(app, newScreen, counts = verb != Verb.Scroll)
    }

    /** Look once more: the UI state of that app on the phone now. */
    override suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? = ctx.sessions[id]?.freshLook(withImage)

    /** How many system commands failed in a row; reset to zero on one success. */
    var commandFailures = 0

    /** This task has already reminded to switch system commands back to the dedicated tool: commands for those kinds of things are not executed afterwards. */
    var commandSteered = false

    companion object {
        val KEY = CapabilityKey<PhoneCapability>(PHONE)
        private val SECTION_VERBS = setOf(Verb.LaunchApp, Verb.ListApps)

        /** The application access rules section (capabilities/app-access.md). */
        private const val APP_ACCESS = "app-access"

        /** An action that changes screens in an app: blocked by the screen cap of apps that limit browsing speed. */
        private val BROWSES = setOf(Verb.Tap, Verb.Swipe, Verb.Back, Verb.PressKey, Verb.PhoneGesture)

        /** An action not done by position on the screen: a gentle scroll in the dwell before it cannot make it tap off target. */
        private val IDLE_BEFORE = setOf(Verb.Back, Verb.PressKey, Verb.Scroll)

        /** The number of characters on a screen shown to people (text in input fields and hints do not count). */
        internal fun textChars(s: ScreenSnapshot): Int =
            s.elements.filter { !it.editable && !it.hint }.sumOf { it.name.codePointCount(0, it.name.length) }

        /** All the tools the phone group may provide. */
        fun tools(): List<AgentTool> = PhoneGroup.tools
    }
}

/** This task's phone capability. */
internal val ToolContext.phone: PhoneCapability get() = this[PhoneCapability.KEY]!!
