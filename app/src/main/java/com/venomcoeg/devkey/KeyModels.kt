package com.venomcoeg.devkey

import java.util.Locale

enum class Layer {
    SHELL, CODE, DIGITS, NUMPAD, DIALPAD, NAV, FN, MACROS
}

enum class KeyAction {
    CHAR, PAIR, BACKSPACE, DEL_FORWARD, ENTER, SPACE, TAB, ESC,
    SHIFT, CTRL, ALT,
    ARROW_LEFT, ARROW_UP, ARROW_DOWN, ARROW_RIGHT,
    GEAR, GLOBE,
    LAYER_123, LAYER_CODE, LAYER_NAV, LAYER_FN, LAYER_ABC, LAYER_MACROS,
    OPEN_CODE, EDIT_MACROS,
    FN_FUNCTION,
    NAV_HOME, NAV_END, NAV_PGUP, NAV_PGDN, NAV_WORD_LEFT, NAV_WORD_RIGHT,
    NAV_STOP, NAV_HISTORY, NAV_CLEAR, NAV_CUT_WORD, NAV_CUT_LEFT,
    NAV_CUT, NAV_COPY, NAV_PASTE, NAV_DEL, NAV_INSERT,
    SNIPPET_TEXT, SNIPPET_RUN, SNIPPET_KEYS
}

object KeyStyle {
    const val LETTER = 0
    const val ACTION = 1
    const val MODIFIER = 2
    const val SYMBOL = 3
    const val ACTIVE = 4
    const val ENTER = 5
    const val SPACE = 6
    const val SNIPPET = 7
}

object KeyIcon {
    const val NONE = 0
    const val SHIFT = 1
    const val BACKSPACE = 2
    const val ENTER = 3
    const val GEAR = 4
    const val GLOBE = 5
    const val EDIT = 6
    const val SPACE = 7
    const val ARROW_LEFT = 8
    const val ARROW_UP = 9
    const val ARROW_DOWN = 10
    const val ARROW_RIGHT = 11
}

object KeySwipe {
    const val LEFT = 1
    const val RIGHT = 2
    const val UP = 4
    const val SLIDE = 8
}

/**
 * One key definition. Immutable and built once so rendering and hit testing
 * never allocate during typing.
 */
class KeySpec(
    val action: KeyAction,
    val text: String = "",
    val hint: String = "",
    val subLabel: String = "",
    val arg: String = "",
    val style: Int = KeyStyle.LETTER,
    val icon: Int = KeyIcon.NONE,
    val weight: Float = 1f,
    val longPress: KeyAction? = null,
    val swipe: Int = 0,
    val hintIsLegend: Boolean = false,
    val uppercase: Boolean = false,
    val repeatable: Boolean = false
) {
    val upperText: String = if (uppercase) text.uppercase(Locale.ROOT) else text

    val hasPopup: Boolean
        get() = icon == KeyIcon.NONE &&
            style != KeyStyle.SPACE &&
            (action == KeyAction.CHAR || action == KeyAction.PAIR) &&
            text.length <= 4

    val isModifier: Boolean
        get() = action == KeyAction.SHIFT || action == KeyAction.CTRL || action == KeyAction.ALT

    val isLayerKey: Boolean
        get() = action == KeyAction.LAYER_123 || action == KeyAction.LAYER_CODE ||
            action == KeyAction.LAYER_NAV || action == KeyAction.LAYER_FN ||
            action == KeyAction.LAYER_ABC || action == KeyAction.LAYER_MACROS ||
            action == KeyAction.OPEN_CODE
}

class KeyRow(val keys: List<KeySpec>, val heightScale: Float = 1f)

class KeyLayer(val rows: List<KeyRow>) {
    val keys: List<KeySpec> = rows.flatMap { it.keys }
    val rowStarts: IntArray = IntArray(rows.size).also { starts ->
        var index = 0
        for (i in rows.indices) {
            starts[i] = index
            index += rows[i].keys.size
        }
    }
}
