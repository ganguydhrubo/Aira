package com.ganguydhrubo.aira.cap.phone.shell

import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import com.ganguydhrubo.aira.core.screen.uistate.SystemAction

/**
 * Standard Android intents used for system actions: set an alarm, a timer, open the alarm list (AlarmClock), and open a prefilled new event (the insert page of CalendarContract).
 * First written as an Android-independent [Spec] (compared directly in unit tests), then turned into an [Intent]. The built-in helper lets only these kinds through ([allowed]), and does not launch arbitrary intents for Aira.
 */
object SystemIntents {
    /** The event insert page is matched by type: the type is stated directly and does not rely on the calendar provider to look it up (looking it up needs calendar visibility). */
    const val EVENTS_TYPE = "vnd.android.cursor.dir/event"
    const val EVENTS_URI = "content://${CalendarContract.AUTHORITY}/events"

    /** Aira's compatibility self-check page: after the built-in helper recognises this component it opens it directly onto Aira's display with shell identity, not going by [allowed]. */
    const val OWN_PAGE_CLASS = "com.ganguydhrubo.aira.selfcheck.SelfCheckTargetActivity"

    /** A page that can take this intent; [system] is a system-bundled app. */
    data class Handler(val packageName: String, val className: String, val system: Boolean)

    /**
     * Which one to hand to: if there is only one it is that; if the user set a default ([defaultPackage], the package the system resolves by default, not a chooser) the default is used;
     * otherwise system-bundled ones are picked first, then by order. Pointed straight at that page: a quietly set action should not leave a "which one to use" chooser on Aira's display.
     * Null if there is none (not supported, and the model falls back to operating the UI).
     */
    fun choose(handlers: List<Handler>, defaultPackage: String?): Handler? =
        handlers.singleOrNull()
            ?: handlers.firstOrNull { it.packageName == defaultPackage }
            ?: handlers.firstOrNull { it.system }
            ?: handlers.firstOrNull()

    /** The content of an intent: action, data and type, extras (only Int, Long, Boolean, String, integer lists). */
    data class Spec(val action: String, val data: String? = null, val type: String? = null, val extras: Map<String, Any> = emptyMap())

    fun spec(a: SystemAction): Spec = when (a) {
        is SystemAction.SetAlarm -> Spec(AlarmClock.ACTION_SET_ALARM, extras = buildMap {
            put(AlarmClock.EXTRA_HOUR, a.hour)
            put(AlarmClock.EXTRA_MINUTES, a.minute)
            // Without opening the clock's UI: set directly
            put(AlarmClock.EXTRA_SKIP_UI, true)
            a.label?.let { put(AlarmClock.EXTRA_MESSAGE, it) }
            if (a.days.isNotEmpty()) put(AlarmClock.EXTRA_DAYS, ArrayList(a.days))
            a.vibrate?.let { put(AlarmClock.EXTRA_VIBRATE, it) }
        })
        is SystemAction.SetTimer -> Spec(AlarmClock.ACTION_SET_TIMER, extras = buildMap {
            put(AlarmClock.EXTRA_LENGTH, a.seconds)
            put(AlarmClock.EXTRA_SKIP_UI, true)
            a.label?.let { put(AlarmClock.EXTRA_MESSAGE, it) }
        })
        SystemAction.ShowAlarms -> Spec(AlarmClock.ACTION_SHOW_ALARMS)
        is SystemAction.AddCalendarEvent -> Spec(Intent.ACTION_INSERT, EVENTS_URI, EVENTS_TYPE, buildMap {
            put(CalendarContract.Events.TITLE, a.title)
            put(CalendarContract.EXTRA_EVENT_BEGIN_TIME, a.beginMs)
            a.endMs?.let { put(CalendarContract.EXTRA_EVENT_END_TIME, it) }
            if (a.allDay) put(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
            a.location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            a.description?.let { put(CalendarContract.Events.DESCRIPTION, it) }
        })
    }

    /** The built-in helper launches only these kinds for Aira: the action is in the table, and what is inserted can only be an event. */
    fun allowed(action: String?, data: String?): Boolean = when (action) {
        AlarmClock.ACTION_SET_ALARM, AlarmClock.ACTION_SET_TIMER, AlarmClock.ACTION_SHOW_ALARMS -> data == null
        Intent.ACTION_INSERT -> data == EVENTS_URI
        else -> false
    }

    fun toIntent(s: Spec): Intent {
        val i = Intent(s.action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        when {
            s.data != null && s.type != null -> i.setDataAndType(Uri.parse(s.data), s.type)
            s.data != null -> i.data = Uri.parse(s.data)
            s.type != null -> i.type = s.type
        }
        for ((k, v) in s.extras) when (v) {
            is Int -> i.putExtra(k, v)
            is Long -> i.putExtra(k, v)
            is Boolean -> i.putExtra(k, v)
            is String -> i.putExtra(k, v)
            is ArrayList<*> -> i.putIntegerArrayListExtra(k, ArrayList(v.filterIsInstance<Int>()))
            else -> error("unsupported extra $k")
        }
        return i
    }
}
