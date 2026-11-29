package com.ganguydhrubo.aira.settings

/**
 * Accent colour (main buttons, selection, switches, user messages, links): default blue, combined freely with light/dark ([ThemeMode]).
 * Green, orange and red are not offered: they already mean success, needs you and error. For the value of each colour see `palette` in `ui/theme/Colors.kt`.
 */
enum class ThemeAccent {
    Blue, Indigo, Purple, Pink, Teal, Graphite;

    companion object {
        fun parse(s: String?): ThemeAccent = entries.firstOrNull { it.name == s } ?: Blue
    }
}
