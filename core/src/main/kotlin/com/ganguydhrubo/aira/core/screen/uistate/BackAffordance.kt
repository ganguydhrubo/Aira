package com.ganguydhrubo.aira.core.screen.uistate

/**
 * Recognise a "back" control among a screen's interactive elements, used as the fallback when back injection fails.
 *
 * Recognition order (the earlier the more trustworthy): the name exactly hits a back word -> the name contains a back word -> an icon-type control with no name at the top left.
 * If none is recognised it returns null, and the caller decides whether to force a tap, with no blind tap here.
 */
object BackAffordance {
    private val EXACT = setOf(
        "go back", "back button",
        "back", "navigate up", "previous",
        "←", "↩", "‹", "<",
    )
    // Does not include "back": its substrings would wrongly hit feedback/backup/background
    private val CONTAINS = listOf("go back", "previous", "navigate up")
    private val ICON_ROLES = setOf("ImageButton", "AppCompatImageButton", "ImageView", "Image")
    // The last segment of the back control's resource id (with the package name and the /id/ prefix removed)
    private val RESOURCE_SEGMENTS = setOf("back", "navigate_up", "arrow_back", "btn_back", "toolbar_back", "action_bar_up")

    fun find(elements: List<UiElement>, screenWidth: Int, screenHeight: Int): UiElement? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val clickable = elements.filter { it.clickable }
        clickable.firstOrNull { isExact(it.name) }?.let { return it }
        clickable.firstOrNull { isBackResource(it.resourceId) }?.let { return it }
        clickable.firstOrNull { isBackLike(it.name) }?.let { return it }
        return clickable.firstOrNull { it.name.isBlank() && isTopLeftIcon(it, screenWidth, screenHeight) }
    }

    private fun isExact(name: String): Boolean {
        val n = name.trim().lowercase()
        return n.isNotEmpty() && n in EXACT
    }

    private fun isBackLike(name: String): Boolean {
        val n = name.trim().lowercase()
        return n.isNotEmpty() && CONTAINS.any { n.contains(it) }
    }

    private fun isBackResource(id: String?): Boolean {
        if (id == null) return false
        return id.substringAfterLast('/').lowercase() in RESOURCE_SEGMENTS
    }

    private fun isTopLeftIcon(e: UiElement, screenWidth: Int, screenHeight: Int): Boolean =
        e.role in ICON_ROLES &&
            e.centerX <= screenWidth * TOP_LEFT_X &&
            e.centerY <= screenHeight * TOP_LEFT_Y

    private const val TOP_LEFT_X = 0.2
    private const val TOP_LEFT_Y = 0.15
}
