package com.venomcoeg.devkey

import android.content.SharedPreferences
import android.content.res.Configuration

class KeyboardPalette(
    val dark: Boolean,
    val cyber: Boolean,
    val background: Int,
    val keyLetter: Int,
    val keyAction: Int,
    val keyModifier: Int,
    val keySpace: Int,
    val keySymbol: Int,
    val keySymbolBorder: Int,
    val border: Int,
    val textPrimary: Int,
    val textMuted: Int,
    val textHint: Int,
    val hintOnSymbol: Int,
    val accent: Int,
    val accentDark: Int,
    val onAccent: Int,
    val accentText: Int,
    val pressedLetter: Int,
    val pressedAction: Int,
    val pressedModifier: Int,
    val pressedSpace: Int,
    val pressedSymbol: Int,
    val pressedAccent: Int,
    val popupBackground: Int,
    val popupBorder: Int,
    val globe: Int,
    val badge: Int
)

/**
 * Resolves the TermKey-style palette from preferences. Colors are plain Ints
 * so the keyboard view can cache everything without resource lookups on draw.
 *
 * Dark theme uses the cyber-tech palette: carbon background, dark green keys,
 * neon green borders/glow (`cyber = true`) — drawn entirely on Canvas.
 */
object KeyboardTheme {

    fun defaultPalette(): KeyboardPalette = darkPalette(DevKeyPrefs.DEFAULT_ACCENT)

    fun resolve(prefs: SharedPreferences, uiMode: Int): KeyboardPalette {
        val mode = prefs.getString(DevKeyPrefs.KEY_THEME_MODE, DevKeyPrefs.DEFAULT_THEME_MODE)
            ?: DevKeyPrefs.DEFAULT_THEME_MODE
        val dark = when (mode) {
            DevKeyPrefs.THEME_DARK -> true
            DevKeyPrefs.THEME_LIGHT -> false
            else -> (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        val accentName = prefs.getString(DevKeyPrefs.KEY_ACCENT, DevKeyPrefs.DEFAULT_ACCENT)
            ?: DevKeyPrefs.DEFAULT_ACCENT
        return if (dark) darkPalette(accentName) else lightPalette(accentName)
    }

    private fun accentPair(name: String): Pair<Long, Long> = when (name) {
        DevKeyPrefs.ACCENT_CYAN -> Pair(0x38BDF8L, 0x0277BDL)
        DevKeyPrefs.ACCENT_PURPLE -> Pair(0x8B7CF6L, 0x634FE0L)
        DevKeyPrefs.ACCENT_AMBER -> Pair(0xF5B454L, 0xB45309L)
        DevKeyPrefs.ACCENT_RED -> Pair(0xF47067L, 0xD63B36L)
        DevKeyPrefs.ACCENT_HACKER -> Pair(0x00FF66L, 0x00A844L)
        else -> Pair(0x3DDCC4L, 0x0B8576L)
    }

    private fun darkPalette(accentName: String): KeyboardPalette {
        val bright = accentPair(accentName).first
        val onAccent = 0x04140AL
        return KeyboardPalette(
            dark = true,
            cyber = true,
            background = c(0x090D0AL),
            keyLetter = c(blend(bright, 0x07100BL, 0.92f)),
            keyAction = c(blend(bright, 0x06140DL, 0.88f)),
            keyModifier = c(blend(bright, 0x06130CL, 0.86f)),
            keySpace = c(blend(bright, 0x07100BL, 0.92f)),
            keySymbol = c(blend(bright, 0x081A10L, 0.86f)),
            keySymbolBorder = c(blend(bright, 0x0B2A18L, 0.40f)),
            border = c(bright),
            textPrimary = c(0xE6FFF0L),
            textMuted = c(0xA9E8C2L),
            textHint = c(0x8FE8ACL),
            hintOnSymbol = c(0xA8FFD0L),
            accent = c(bright),
            accentDark = c(blend(bright, onAccent, 0.22f)),
            onAccent = c(onAccent),
            accentText = c(bright),
            pressedLetter = c(blend(bright, 0x0A2415L, 0.62f)),
            pressedAction = c(blend(bright, 0x0A2415L, 0.55f)),
            pressedModifier = c(blend(bright, 0x0A2415L, 0.55f)),
            pressedSpace = c(blend(bright, 0x0A2415L, 0.62f)),
            pressedSymbol = c(blend(bright, 0x0A2415L, 0.55f)),
            pressedAccent = c(blend(bright, 0xFFFFFFL, 0.24f)),
            popupBackground = c(0x0A1F11L),
            popupBorder = c(bright),
            globe = c(bright),
            badge = c(bright)
        )
    }

    private fun lightPalette(accentName: String): KeyboardPalette {
        val dim = accentPair(accentName).second
        return KeyboardPalette(
            dark = false,
            cyber = false,
            background = c(0xDFE5EEL),
            keyLetter = c(0xFFFFFFL),
            keyAction = c(0xCFD8E4L),
            keyModifier = c(0xD2DCF2L),
            keySpace = c(0xCDD6E2L),
            keySymbol = c(0xDCEDEBL),
            keySymbolBorder = c(0x9FD0C9L),
            border = c(0xBEC9D9L),
            textPrimary = c(0x0B1526L),
            textMuted = c(0x5E6E84L),
            textHint = c(0x6C7C92L),
            hintOnSymbol = c(0x2B7A72L),
            accent = c(dim),
            accentDark = c(blend(dim, 0x000000L, 0.14f)),
            onAccent = c(0xFFFFFFL),
            accentText = c(dim),
            pressedLetter = c(0xE4EBF4L),
            pressedAction = c(0xBCC8D8L),
            pressedModifier = c(0xBFCBE8L),
            pressedSpace = c(0xB9C5D4L),
            pressedSymbol = c(0xC8E3DFL),
            pressedAccent = c(blend(dim, 0x000000L, 0.14f)),
            popupBackground = c(0xFFFFFFL),
            popupBorder = c(0xAEBBCEL),
            globe = c(0x12A5E8L),
            badge = c(0x9A7420L)
        )
    }

    private fun blend(a: Long, b: Long, t: Float): Long {
        val ar = ((a shr 16) and 0xFF).toFloat()
        val ag = ((a shr 8) and 0xFF).toFloat()
        val ab = (a and 0xFF).toFloat()
        val br = ((b shr 16) and 0xFF).toFloat()
        val bg = ((b shr 8) and 0xFF).toFloat()
        val bb = (b and 0xFF).toFloat()
        val r = (ar + (br - ar) * t).toLong().coerceIn(0, 255)
        val g = (ag + (bg - ag) * t).toLong().coerceIn(0, 255)
        val bl = (ab + (bb - ab) * t).toLong().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or bl
    }

    private fun c(hex: Long): Int = (0xFF000000L or (hex and 0xFFFFFFL)).toInt()
}
