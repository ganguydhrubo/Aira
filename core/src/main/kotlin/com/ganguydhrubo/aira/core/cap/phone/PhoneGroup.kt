package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.screen.uistate.ScreenFamily
import com.ganguydhrubo.aira.core.screen.uistate.tools.ScreenTool
import com.ganguydhrubo.aira.core.tool.AgentTool

/** The id of the phone capability, also the prefix of the phone's tool names. */
const val PHONE = "phone"

/** The snapshotId of a phone screen read starts with it (both the port's random index and the stable index are), so the index tells it is the phone's. */
const val PHONE_SNAPSHOT_PREFIX = "p"

/** The phone's set of screen tools: the experience route records only what is done on the phone. */
internal val PHONE_FAMILY = ScreenFamily(PHONE, snapshotPrefix = PHONE_SNAPSHOT_PREFIX, routable = true, sandboxCallable = true, ownPrompts = setOf("observe", "back", "scroll", "type_text", "clear_text"))

/** Phone-specific tools. */
internal interface PhoneTool : AgentTool {
    override val capability: String get() = PHONE
    override val sandboxCallable: Boolean get() = true
}

/**
 * The phone group: that set of screen tools (read screen, view picture, tap, swipe, input, key press, diagnose the screen), plus list and open apps and links,
 * mark whether an app stays or closes at task end, set alarms, timers and events through standard system interfaces, and turn wheels. In the order sent to the model.
 */
internal object PhoneGroup {
    val tools: List<AgentTool> = ScreenTool.of(PHONE_FAMILY) + listOf(
        PhoneQuery, PhoneFind, PhoneExtract, PhoneCollect, PhoneWait, PhoneEventTool,
        PhoneDialog, PhoneGesture, PhoneSmsLogin, SetWheel, PhoneRun, DoEach, PhoneCommand, ListApps, LaunchApp, AppAfterTask, ShareText, ShareAudio, ShareImage, ShareVideo, OpenLink,
        SetAlarm, SetTimer, ShowAlarms, AddCalendarEvent, BulkAddCalendarEvents,
    )
}
