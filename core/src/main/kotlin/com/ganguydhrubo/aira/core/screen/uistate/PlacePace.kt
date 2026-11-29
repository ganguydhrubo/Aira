package com.ganguydhrubo.aira.core.screen.uistate

/** What `pace` in site knowledge and app knowledge says about how fast this website or app wants to be browsed (for in-app pacing see [com.ganguydhrubo.aira.core.cap.phone.AppPacing]). */
enum class PlacePace {
    /** No special statement. */
    NORMAL,
    /** This website or app limits browsing speed (looking too fast or too much gets blocked): stay longer on each page, and look at fewer pages and screens in a task. */
    CAREFUL;

    companion object {
        /** The value in the site knowledge header (`careful`; null if not written). */
        fun of(value: String?): PlacePace = if (value == "careful") CAREFUL else NORMAL
    }
}
