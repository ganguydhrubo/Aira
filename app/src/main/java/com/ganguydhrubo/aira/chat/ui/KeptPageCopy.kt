package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.cap.web.KeptPageClose
import com.ganguydhrubo.aira.i18n.tr

/** How the page kept running in the background is described in the UI: how long is left, and why it closed. */
object KeptPageCopy {
    /** "1 h 52 min", "2 h", "8 min"; under a minute is said as one minute. */
    fun duration(ms: Long): String {
        val minutes = ((ms.coerceAtLeast(0) + 59_999) / 60_000).coerceAtLeast(1)
        val h = (minutes / 60).toInt()
        val m = (minutes % 60).toInt()
        return when {
            h == 0 -> tr(R.string.kept_m, m)
            m == 0 -> tr(R.string.kept_h, h)
            else -> tr(R.string.kept_hm, h, m)
        }
    }

    /** How to say that it closes automatically in [ms] (fits into "Closes automatically in ..."). */
    fun closesIn(ms: Long): String = duration(ms)

    /** The reason it closed; when it cannot be identified (an old record, or none recorded) it is said as "Aira exited". */
    fun reason(wire: String?): String = when (KeptPageClose.of(wire)) {
        KeptPageClose.Expired -> tr(R.string.kept_reason_expired)
        KeptPageClose.Memory -> tr(R.string.kept_reason_memory)
        KeptPageClose.Crashed -> tr(R.string.kept_reason_crashed)
        KeptPageClose.User -> tr(R.string.kept_reason_user)
        KeptPageClose.Replaced -> tr(R.string.kept_reason_replaced)
        KeptPageClose.AppExit, null -> tr(R.string.kept_reason_app_exit)
    }

    /** The line under that turn: "Background page closed (reason)"; when no reason was recorded (just closed, or Aira exited midway) no reason is given. */
    fun closedNote(wire: String?): String = if (KeptPageClose.of(wire) == null) tr(R.string.kept_closed_plain) else tr(R.string.kept_closed_note, reason(wire))
}
