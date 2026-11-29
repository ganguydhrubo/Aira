package com.ganguydhrubo.aira.settings

/** UI colour theme: follow the system (default), always light, always dark. */
enum class ThemeMode {
    System, Light, Dark;

    companion object {
        fun parse(s: String?): ThemeMode = entries.firstOrNull { it.name == s } ?: System
    }
}
