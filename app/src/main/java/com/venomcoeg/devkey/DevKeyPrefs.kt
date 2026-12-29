package com.venomcoeg.devkey

object DevKeyPrefs {
    const val PREFS_NAME = "devkey_prefs"

    const val KEY_HEIGHT_DP = "key_height_dp"
    const val DEFAULT_KEY_HEIGHT_DP = 41
    const val MIN_KEY_HEIGHT_DP = 34
    const val MAX_KEY_HEIGHT_DP = 64

    const val KEY_THEME_MODE = "theme_mode"
    const val THEME_SYSTEM = "system"
    const val THEME_DARK = "dark"
    const val THEME_LIGHT = "light"
    const val DEFAULT_THEME_MODE = THEME_SYSTEM

    const val KEY_ACCENT = "accent"
    const val ACCENT_HACKER = "hacker"
    const val ACCENT_MINT = "mint"
    const val ACCENT_CYAN = "cyan"
    const val ACCENT_PURPLE = "purple"
    const val ACCENT_AMBER = "amber"
    const val ACCENT_RED = "red"
    const val DEFAULT_ACCENT = ACCENT_HACKER

    const val KEY_BORDERS = "key_borders"
    const val KEY_POPUP = "key_popup"
    const val KEY_HAPTICS = "haptics"
    const val KEY_SPACE_CURSOR = "space_cursor"
    const val KEY_SWIPES = "key_swipes"
    const val KEY_WORD_BOUNDARY_PAUSE = "word_boundary_pause"
    const val KEY_AUTO_HIDE_ICON = "auto_hide_icon"
    const val KEY_LONG_PRESS_DELAY = "long_press_delay_ms"
    const val DEFAULT_LONG_PRESS_DELAY = 350
    const val MIN_LONG_PRESS_DELAY = 200
    const val MAX_LONG_PRESS_DELAY = 700
    const val LONG_PRESS_DELAY_STEP = 25
}
