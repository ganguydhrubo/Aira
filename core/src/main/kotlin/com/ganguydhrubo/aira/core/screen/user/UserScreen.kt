package com.ganguydhrubo.aira.core.screen.user

/** One line of text on the screen: [x]/[y] is its center, in the same 0-999 coordinates as tapping (top left 0,0). */
data class ScreenLine(val text: String, val x: Int, val y: Int)

/**
 * "The screen right now" sent by the user: when the screenshot button in the capsule or card is double-tapped, the screen the user was looking at on their home screen.
 * It is not the same as an image picked from the gallery or files: it says "I am looking at this now", and carries the foreground app, the time of capture and the text on the screen.
 * [packageName]/[appLabel] is the foreground app (null if unreadable); when [blocked] the page does not allow screenshots (screenshot protection), there is no picture, and [lines] is empty too;
 * [lines] is the text on the screen (from the accessibility tree, plus recognised text when the tree is inadequate), and with [fromOcr] some of it is recognised text.
 */
data class UserScreen(
    val id: String,
    val takenAt: Long,
    val packageName: String?,
    val appLabel: String?,
    val blocked: Boolean = false,
    val lines: List<ScreenLine> = emptyList(),
    val fromOcr: Boolean = false,
) {
    /** How to refer to that app: the name if it has one, otherwise the package name. */
    val app: String get() = appLabel?.takeIf(String::isNotBlank) ?: packageName ?: UNKNOWN_APP

    companion object {
        const val UNKNOWN_APP = "an app"
    }
}

/** Fetch the screen the user sent in this conversation by number: the description and the screenshot may both be gone (null if unreadable). */
interface UserScreenSource {
    suspend fun screen(id: String): UserScreen?

    /** The captured picture (JPEG or PNG); null for a page that does not allow screenshots, or when unreadable. */
    suspend fun image(id: String): ByteArray?
}

/** A screen captured but not yet sent: the picture ([jpeg], null when screenshots are not allowed) and the description ([screen], its number is only fixed when it is stored in the conversation). */
class CapturedScreen(val jpeg: ByteArray?, val screen: UserScreen, val sourcePackages: Set<String> = setOfNotNull(screen.packageName))
