package com.ganguydhrubo.aira.task

/**
 * What the picture-in-picture small window shows on the web UI (pure logic, [TaskRun] updates it by this every half second).
 *
 * The picture of the small window comes from the current tab attached to the web display. Only when reading a web page in a temporary background tab (`web_read_page` with an address),
 * the web display has no tab and what is drawn is only a white block: this does not count as being on the web, the small window does not appear, and the floating capsule is also shown as a conversation card;
 * as soon as a visible page is opened it is shown as usual. When the page is in the user's hands (during takeover) it still counts as being on the web, only no picture is shown.
 */
enum class WebPreview(val open: Boolean) {
    /** Not on the web: does not count as being on the web, and the picture does not move (it was already cleared when the surface was switched). */
    Off(false),

    /** On the web but with no visible tab (reading only in a background temporary tab): does not count as being on the web, clear the picture. */
    NoPage(false),

    /** On the web, the page is in the user's hands: counts as being on the web, no picture is shown. */
    Hidden(true),

    /** On the web, there is a visible page: show the latest frame. */
    Frames(true);

    companion object {
        fun of(onWeb: Boolean, hasTab: Boolean, handedOver: Boolean): WebPreview = when {
            !onWeb -> Off
            !hasTab -> NoPage
            handedOver -> Hidden
            else -> Frames
        }
    }
}
