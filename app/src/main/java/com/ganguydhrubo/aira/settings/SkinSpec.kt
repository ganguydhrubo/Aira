package com.ganguydhrubo.aira.settings

/** How blurred the background image is. */
enum class SkinBlur {
    Off, Light, Strong;

    companion object {
        fun parse(s: String?): SkinBlur = entries.firstOrNull { it.name == s } ?: Light
    }
}

/**
 * Background image (skin) settings. The image itself is in `files/skin/` (see `ui/theme/SkinImage.kt`); this only says how to show it.
 *
 * - [version]: 0 means no image (solid colour background); each time the image is changed it gets a new value, and the UI re-reads the image by it.
 * - [scrim]: the page background-colour mask laid over the image, a percentage limited to [MIN_SCRIM]-[MAX_SCRIM], which keeps the text legible.
 * - [focus]: the position shown when the image is cropped, -1 top, 0 centre, 1 bottom.
 * - When [accentFromImage] is on and a colour was obtained at import ([hue], hue 0-360), the accent colour follows the image instead of the one chosen in settings.
 */
data class SkinSpec(
    val version: Long = 0L,
    val scrim: Int = DEFAULT_SCRIM,
    val blur: SkinBlur = SkinBlur.Light,
    val focus: Float = 0f,
    val accentFromImage: Boolean = true,
    val hue: Float? = null,
) {
    val active: Boolean get() = version != 0L

    /** The hue when the image's colour is to be used as the accent colour right now, otherwise null. */
    val accentHue: Float? get() = hue.takeIf { active && accentFromImage }

    companion object {
        const val MIN_SCRIM = 75
        const val MAX_SCRIM = 92
        const val DEFAULT_SCRIM = 82
    }
}
