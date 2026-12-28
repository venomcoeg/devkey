package com.venomcoeg.devkey

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.util.SparseBooleanArray
import android.util.SparseLongArray
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.GridLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object DevKeyPrefs {
    const val PREFS_NAME = "devkey_prefs"
    const val KEY_KEYBOARD_HEIGHT_SCALE = "keyboard_height_scale"
    const val DEFAULT_KEYBOARD_HEIGHT_SCALE = 1.0f
    const val MIN_KEYBOARD_HEIGHT_SCALE = 0.75f
    const val MAX_KEYBOARD_HEIGHT_SCALE = 1.30f
}

class DevKeyService : InputMethodService(), DevKeyboardView.Listener {

    private enum class ShiftState { OFF, SHIFT_ONCE, CAPS_LOCK }

    private data class LetterKey(
        val view: Button,
        val base: Char,
        val lowerText: String,
        val upperText: String,
        val primarySymbol: String,
        val secondarySymbol: String
    )
    private data class KeyboardRow(val view: View, val baseHeightPx: Int)
    private data class KeyTextMetric(val view: Button, val baseTextSizePx: Float)

    private val graphemeIterator: BreakIterator = BreakIterator.getCharacterInstance()

    private lateinit var prefs: SharedPreferences
    private var cachedKeyboardScale = DevKeyPrefs.DEFAULT_KEYBOARD_HEIGHT_SCALE
    private val preferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == DevKeyPrefs.KEY_KEYBOARD_HEIGHT_SCALE) {
                cachedKeyboardScale = readKeyboardScalePreference()
            }
        }

    private lateinit var keyboardRoot: View
    private lateinit var emojiPanel: View
    private lateinit var emojiGrid: GridLayout
    private lateinit var shiftButton: Button
    private lateinit var shiftSelectButton: Button
    private lateinit var ctrlButton: Button
    private lateinit var symbolBackspaceButton: Button
    private lateinit var symbolPanel: View
    private lateinit var numpadPanel: View

    private var shiftTextColorOn = 0
    private var shiftTextColorOff = 0
    private var shiftDescOff = ""
    private var shiftDescOnce = ""
    private var shiftDescCaps = ""

    private val letterKeys = mutableListOf<LetterKey>()
    private val keyboardRows = mutableListOf<KeyboardRow>()
    private val keyTextMetrics = mutableListOf<KeyTextMetric>()
    private val normalModeRows = mutableListOf<View>()
    private val letterRows = mutableListOf<View>()
    private val emojiCells = mutableListOf<TextView>()

    private val letterKeyByView = HashMap<View, LetterKey>()
    private val charTextByView = HashMap<View, String>()
    private val numberKeySuperscriptByView = HashMap<View, String>()

    // Monotonic counter bumped whenever this IME mutates text/selection.
    // Letters and digits commit on ACTION_DOWN for Gboard-like immediacy;
    // a long press replaces that just-committed character only when no other
    // IME action happened in between (guards against multi-touch typing,
    // backspace, cursor moves, etc.).
    private var inputGeneration = 0L
    private val commitGenerationByPointer = SparseLongArray()
    private val longPressSecondaryByPointer = SparseBooleanArray()

    private var emojiPanelBaseHeightPx = 0
    private var emojiCellBaseHeightPx = 0
    private var emojiGridPopulated = false
    private var currentKeyboardScale = DevKeyPrefs.DEFAULT_KEYBOARD_HEIGHT_SCALE
    private var hasAppliedScale = false
    private var appliedEmojiScale = Float.NaN
    private var lastDisplayWidthPx = 0
    private var lastDisplayHeightPx = 0
    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED

    private var shiftState = ShiftState.OFF
    private var ctrlActive = false
    private var isEmojiPanelVisible = false
    private var isSymbolPageVisible = false
    private var isNumpadMode = false

    private var renderedShiftState: ShiftState? = null
    private var renderedUpper: Boolean? = null

    private var lastShiftTapTime = 0L
    private var lastSftTapTime = 0L

    private val shiftSelectActive: Boolean
        get() = shiftState != ShiftState.OFF

    override fun onCreate() {
        super.onCreate()
        prefs = applicationContext.getSharedPreferences(DevKeyPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        cachedKeyboardScale = readKeyboardScalePreference()
        prefs.registerOnSharedPreferenceChangeListener(preferenceChangeListener)
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard_view, null)
        bindKeyboard(view)
        updateKeyboardViewVisibility()
        applyKeyboardScalePreference(force = true)
        rememberDisplayGeometry()
        updateShiftState(force = true)
        updateCtrlState()
        return view
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        resetInputSessionState()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        resetInputSessionState()
        applyInputTypeMode(info)
        refreshKeyboardScaleIfNeeded()
    }

    override fun onFinishInput() {
        resetInputSessionState()
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        resetInputSessionState()
        super.onFinishInputView(finishingInput)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        resetInputSessionState()
        refreshKeyboardScaleIfNeeded()
    }

    override fun onWindowHidden() {
        resetInputSessionState()
        super.onWindowHidden()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        resetInputSessionState()
        if (!::keyboardRoot.isInitialized) return
        val metrics = resources.displayMetrics
        val geometryChanged = metrics.widthPixels != lastDisplayWidthPx ||
            metrics.heightPixels != lastDisplayHeightPx ||
            newConfig.orientation != lastOrientation
        rememberDisplayGeometry()
        if (geometryChanged || !hasAppliedScale) {
            applyKeyboardScalePreference(force = true)
        }
    }

    override fun onDestroy() {
        resetInputSessionState()
        if (::prefs.isInitialized) {
            prefs.unregisterOnSharedPreferenceChangeListener(preferenceChangeListener)
        }
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * Clears every transient input state. Called from all IME lifecycle
     * callbacks so split-screen focus switches never leave a pointer, pressed
     * key, pending timer or temporary lock flag stuck.
     */
    private fun resetInputSessionState() {
        resetKeyboardTouches()
        shiftState = ShiftState.OFF
        lastShiftTapTime = 0L
        lastSftTapTime = 0L
        ctrlActive = false
        isEmojiPanelVisible = false
        isSymbolPageVisible = false
        commitGenerationByPointer.clear()
        longPressSecondaryByPointer.clear()
        if (::shiftButton.isInitialized) {
            updateShiftState()
            updateCtrlState()
        }
        if (::keyboardRoot.isInitialized) {
            updateKeyboardViewVisibility()
            updateSftButtonVisual()
        }
    }

    private fun resetKeyboardTouches() {
        if (::keyboardRoot.isInitialized) {
            (keyboardRoot as? DevKeyboardView)?.resetTouchState()
        }
    }

    private fun rememberDisplayGeometry() {
        val metrics = resources.displayMetrics
        lastDisplayWidthPx = metrics.widthPixels
        lastDisplayHeightPx = metrics.heightPixels
        lastOrientation = resources.configuration.orientation
    }

    private fun refreshKeyboardScaleIfNeeded() {
        if (!::keyboardRoot.isInitialized) return
        val scale = cachedKeyboardScale
        val metrics = resources.displayMetrics
        val orientation = resources.configuration.orientation
        val geometryChanged = metrics.widthPixels != lastDisplayWidthPx ||
            metrics.heightPixels != lastDisplayHeightPx ||
            orientation != lastOrientation
        if (geometryChanged) {
            rememberDisplayGeometry()
        }
        if (!hasAppliedScale || geometryChanged || scale != currentKeyboardScale) {
            applyKeyboardScale(scale, force = geometryChanged)
        }
    }

    private fun readKeyboardScalePreference(): Float {
        return prefs.getFloat(
            DevKeyPrefs.KEY_KEYBOARD_HEIGHT_SCALE,
            DevKeyPrefs.DEFAULT_KEYBOARD_HEIGHT_SCALE
        ).coerceIn(
            DevKeyPrefs.MIN_KEYBOARD_HEIGHT_SCALE,
            DevKeyPrefs.MAX_KEYBOARD_HEIGHT_SCALE
        )
    }

    override fun onKeyDown(key: View, pointerId: Int) {
        // Any other key breaks the double-tap windows, so pressing a key
        // between two taps never turns into a double tap (Shift/Caps Lock
        // or Sft sticky Shift).
        if (key.id != R.id.key_shift) {
            lastShiftTapTime = 0L
        }
        if (key.id != R.id.key_shift_select) {
            lastSftTapTime = 0L
        }
        commitGenerationByPointer.delete(pointerId)
        longPressSecondaryByPointer.delete(pointerId)
        when (key.id) {
            R.id.key_copy -> performCopy()
            R.id.key_paste -> performPaste()
            R.id.key_backspace, R.id.emoji_backspace_button,
            R.id.numpad_backspace, R.id.symbol_backspace -> deleteBackward()
            R.id.key_cursor_left -> sendCursorKey(KeyEvent.KEYCODE_DPAD_LEFT)
            R.id.key_cursor_up -> sendCursorKey(KeyEvent.KEYCODE_DPAD_UP)
            R.id.key_cursor_down -> sendCursorKey(KeyEvent.KEYCODE_DPAD_DOWN)
            R.id.key_cursor_right -> sendCursorKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            R.id.key_space -> onCharacterKey(" ")
            // These keys act on release (or long press); key_shift_select also
            // carries tag "char", so it must be excluded from the char path.
            R.id.key_shift, R.id.key_shift_select, R.id.key_ctrl,
            R.id.key_enter, R.id.numpad_enter, R.id.key_toggle_emoji,
            R.id.emoji_abc_button -> Unit
            else -> {
                val letter = letterKeyByView[key]
                if (letter != null) {
                    onLetterKeyDown(letter, pointerId)
                } else {
                    val text = charTextByView[key]
                    if (text != null && onCharacterKey(text) &&
                        numberKeySuperscriptByView.containsKey(key)
                    ) {
                        commitGenerationByPointer.put(pointerId, inputGeneration)
                    }
                }
            }
        }
    }

    override fun onKeyUp(key: View, pointerId: Int) {
        commitGenerationByPointer.delete(pointerId)
        longPressSecondaryByPointer.delete(pointerId)
        // Letters, digits and symbols are already handled on ACTION_DOWN;
        // only keys that need release (modifiers, enter, panels) act here.
        when (key.id) {
            R.id.key_shift -> onShiftKey()
            R.id.key_shift_select -> onSftKeyTap()
            R.id.key_ctrl -> toggleCtrl()
            R.id.key_enter -> sendSpecialKey(KeyEvent.KEYCODE_ENTER)
            R.id.numpad_enter -> sendEnterOrDefaultAction()
            R.id.key_toggle_emoji -> openEmojiPanel()
            R.id.emoji_abc_button -> closeEmojiPanel()
            else -> Unit
        }
    }

    override fun onKeyLongPress(key: View, pointerId: Int): Boolean {
        if (key.id == R.id.key_shift) {
            lastShiftTapTime = 0L
            shiftState = if (shiftState == ShiftState.CAPS_LOCK) {
                ShiftState.OFF
            } else {
                ShiftState.CAPS_LOCK
            }
            updateShiftState()
            key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            return true
        }
        if (key.id == R.id.key_shift_select) {
            lastSftTapTime = 0L
            toggleStickyShift()
            key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            return true
        }
        val superscript = numberKeySuperscriptByView[key]
        if (superscript != null) {
            val commitGeneration = commitGenerationByPointer.get(pointerId, NO_COMMIT_GENERATION)
            commitGenerationByPointer.delete(pointerId)
            longPressSecondaryByPointer.delete(pointerId)
            replaceLastCommitWithText(superscript, commitGeneration)
            key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            return true
        }
        val letter = letterKeyByView[key] ?: return false
        val commitGeneration = commitGenerationByPointer.get(pointerId, NO_COMMIT_GENERATION)
        commitGenerationByPointer.delete(pointerId)
        if (commitGeneration == CTRL_SUPPRESSED_GENERATION) {
            return false
        }
        val useSecondary = longPressSecondaryByPointer.get(
            pointerId,
            shiftState != ShiftState.OFF
        )
        longPressSecondaryByPointer.delete(pointerId)
        val symbol = if (useSecondary) letter.secondarySymbol else letter.primarySymbol
        if (symbol.isEmpty()) return false
        if (commitGeneration >= 0L) {
            // The base letter was committed on ACTION_DOWN for instant
            // response; swap it atomically for the long-press symbol.
            replaceLastCommitWithText(symbol, commitGeneration)
        } else {
            // Fallback when the initial commit could not reach the editor.
            commitLongPressSymbol(symbol)
        }
        key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        return true
    }

    override fun onKeyRepeat(key: View, pointerId: Int) {
        if (key.id == R.id.key_backspace ||
            key.id == R.id.emoji_backspace_button ||
            key.id == R.id.numpad_backspace ||
            key.id == R.id.symbol_backspace
        ) {
            deleteBackward()
        }
    }

    private fun bindKeyboard(root: View) {
        keyboardRoot = root
        val keyboardView = root as DevKeyboardView
        keyboardView.clearKeys()
        keyboardView.setKeyListener(this)

        emojiPanel = root.findViewById(R.id.emoji_panel)
        emojiGrid = root.findViewById(R.id.emoji_grid)
        shiftButton = root.findViewById(R.id.key_shift)
        shiftSelectButton = root.findViewById(R.id.key_shift_select)
        ctrlButton = root.findViewById(R.id.key_ctrl)
        symbolBackspaceButton = root.findViewById(R.id.symbol_backspace)
        symbolPanel = root.findViewById(R.id.symbol_panel)
        numpadPanel = root.findViewById(R.id.numpad_panel)
        isEmojiPanelVisible = false
        isSymbolPageVisible = false
        isNumpadMode = false
        renderedShiftState = null
        renderedUpper = null
        hasAppliedScale = false
        appliedEmojiScale = Float.NaN
        emojiGridPopulated = false
        val density = resources.displayMetrics.density
        emojiPanelBaseHeightPx = (EMOJI_PANEL_BASE_HEIGHT_DP * density).roundToInt()
        emojiCellBaseHeightPx = (EMOJI_CELL_HEIGHT_DP * density).roundToInt()
        emojiGrid.removeAllViews()
        emojiCells.clear()

        shiftTextColorOn = ContextCompat.getColor(this, R.color.devkey_on_accent)
        shiftTextColorOff = ContextCompat.getColor(this, R.color.devkey_text_primary)
        shiftDescOff = getString(R.string.shift_key_off_description)
        shiftDescOnce = getString(R.string.shift_key_once_description)
        shiftDescCaps = getString(R.string.shift_key_caps_lock_description)

        normalModeRows.clear()
        letterRows.clear()
        val rootGroup = root as? ViewGroup
        if (rootGroup != null) {
            for (index in 0 until rootGroup.childCount) {
                val child = rootGroup.getChildAt(index)
                if (child.id != R.id.emoji_panel &&
                    child.id != R.id.symbol_panel &&
                    child.id != R.id.numpad_panel
                ) {
                    normalModeRows.add(child)
                }
            }
        }
        root.findViewById<View>(R.id.row_qwerty)?.let { letterRows.add(it) }
        root.findViewById<View>(R.id.row_asdf)?.let { letterRows.add(it) }
        root.findViewById<View>(R.id.row_zxcv)?.let { letterRows.add(it) }

        letterKeys.clear()
        letterKeyByView.clear()
        charTextByView.clear()
        numberKeySuperscriptByView.clear()
        keyboardRows.clear()
        keyTextMetrics.clear()
        val keys = mutableListOf<Button>()
        collectButtons(root, keys)
        for (key in keys) {
            keyTextMetrics.add(KeyTextMetric(key, key.textSize))
        }
        collectKeyboardRows(root)

        for (key in keys) {
            key.isHapticFeedbackEnabled = true
            when (key.id) {
                R.id.key_shift -> {
                    keyboardView.registerKey(key, longPressDelayMs = SHIFT_HOLD_DELAY_MS)
                }
                R.id.key_shift_select -> {
                    keyboardView.registerKey(key, longPressDelayMs = SHIFT_HOLD_DELAY_MS)
                    key.setOnClickListener { onSftKeyTap() }
                }
                R.id.key_ctrl -> {
                    keyboardView.registerKey(key)
                    key.setOnClickListener { toggleCtrl() }
                }
                R.id.key_copy, R.id.key_paste -> {
                    keyboardView.registerKey(key)
                }
                R.id.key_backspace, R.id.emoji_backspace_button,
                R.id.numpad_backspace, R.id.symbol_backspace -> {
                    keyboardView.registerKey(
                        key,
                        repeatDelayMs = REPEAT_DELAY_MS,
                        repeatIntervalMs = REPEAT_INTERVAL_MS
                    )
                }
                R.id.emoji_abc_button -> {
                    keyboardView.registerKey(key)
                    key.setOnClickListener { closeEmojiPanel() }
                }
                R.id.key_toggle_emoji -> {
                    keyboardView.registerKey(key)
                    key.setOnClickListener { openEmojiPanel() }
                }
                R.id.key_enter -> {
                    keyboardView.registerKey(key)
                    key.setOnClickListener { sendSpecialKey(KeyEvent.KEYCODE_ENTER) }
                }
                R.id.numpad_enter -> {
                    keyboardView.registerKey(key)
                    key.setOnClickListener { sendEnterOrDefaultAction() }
                }
                R.id.key_space -> {
                    keyboardView.registerKey(key)
                }
                else -> {
                    when (key.tag as? String) {
                        "letter" -> {
                            val base = key.text.toString().lowercase(Locale.ROOT).firstOrNull()
                            if (base != null) {
                                val symbols = LETTER_SYMBOLS[base].orEmpty()
                                val primary = symbols.take(1)
                                val secondary = if (symbols.length > 1) symbols.substring(1) else primary
                                val letter = LetterKey(
                                    view = key,
                                    base = base,
                                    lowerText = base.lowercaseChar().toString(),
                                    upperText = base.uppercaseChar().toString(),
                                    primarySymbol = primary,
                                    secondarySymbol = secondary
                                )
                                letterKeys.add(letter)
                                letterKeyByView[key] = letter
                                if (key is SymbolHintButton) {
                                    key.hintText = primary
                                }
                                key.isLongClickable = false
                                keyboardView.registerKey(
                                    key,
                                    longPressDelayMs = LONG_PRESS_DELAY_MS
                                )
                            }
                        }
                        "char" -> {
                            val text = key.text.toString()
                            charTextByView[key] = text
                            val digit = text.firstOrNull()
                            val superscript = if (
                                (key.parent as? View)?.id == R.id.number_row && digit != null
                            ) {
                                NUMBER_SUPERSCRIPTS[digit]
                            } else {
                                null
                            }
                            if (superscript != null) {
                                numberKeySuperscriptByView[key] = superscript
                                keyboardView.registerKey(
                                    key,
                                    longPressDelayMs = LONG_PRESS_DELAY_MS
                                )
                            } else {
                                keyboardView.registerKey(key)
                            }
                        }
                    }
                }
            }
        }

        val cursorButtons = listOf(
            root.findViewById<android.widget.ImageButton>(R.id.key_cursor_left),
            root.findViewById<android.widget.ImageButton>(R.id.key_cursor_up),
            root.findViewById<android.widget.ImageButton>(R.id.key_cursor_down),
            root.findViewById<android.widget.ImageButton>(R.id.key_cursor_right)
        )
        for (btn in cursorButtons) {
            btn.isHapticFeedbackEnabled = true
            keyboardView.registerKey(btn)
        }
    }

    private fun populateEmojiGrid() {
        if (emojiGridPopulated) return
        emojiGridPopulated = true

        val density = resources.displayMetrics.density
        val margin = (EMOJI_CELL_MARGIN_DP * density).roundToInt().coerceAtLeast(0)
        val textColor = ContextCompat.getColor(this, R.color.devkey_text_primary)
        val scale = currentKeyboardScale
        val cellHeight = (emojiCellBaseHeightPx * scale).roundToInt().coerceAtLeast(1)
        val cellTextSizeSp = EMOJI_TEXT_SIZE_SP * scale
        appliedEmojiScale = scale

        for (emoji in EMOJIS) {
            val cell = TextView(this).apply {
                text = emoji
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, cellTextSizeSp)
                setTextColor(textColor)
                setBackground(ContextCompat.getDrawable(this@DevKeyService, R.drawable.key_background))
                isClickable = true
                isFocusable = false
                isFocusableInTouchMode = false
                isHapticFeedbackEnabled = true
                includeFontPadding = false
            }
            val params = GridLayout.LayoutParams().apply {
                width = 0
                height = cellHeight
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(margin, margin, margin, margin)
            }
            cell.layoutParams = params
            cell.setOnClickListener { commitEmoji(emoji) }
            emojiGrid.addView(cell)
            emojiCells.add(cell)
        }
    }

    private fun commitEmoji(emoji: String) {
        clearCtrl()
        clearOneShotShift()
        val ic = currentInputConnection ?: return
        ic.commitText(emoji, 1)
        inputGeneration++
    }

    private fun collectButtons(view: View, out: MutableList<Button>) {
        if (view is Button) out.add(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                collectButtons(view.getChildAt(index), out)
            }
        }
    }

    private fun collectKeyboardRows(root: View) {
        val rootGroup = root as? ViewGroup ?: return
        for (index in 0 until rootGroup.childCount) {
            val child = rootGroup.getChildAt(index)
            if (child.id == R.id.emoji_panel) continue
            if (child.id == R.id.symbol_panel || child.id == R.id.numpad_panel) {
                // Panels wrap their rows; collect each row so keyboard scaling
                // keeps symbol and dialpad row heights in sync with the rest.
                val panel = child as? ViewGroup ?: continue
                for (i in 0 until panel.childCount) {
                    val row = panel.getChildAt(i)
                    val height = row.layoutParams?.height ?: 0
                    if (row is ViewGroup && height > 0) {
                        keyboardRows.add(KeyboardRow(row, height))
                    }
                }
                continue
            }
            val height = child.layoutParams?.height ?: 0
            if (child is ViewGroup && height > 0) {
                keyboardRows.add(KeyboardRow(child, height))
            }
        }
    }

    private fun onCharacterKey(text: String): Boolean {
        clearCtrl()
        val ic = currentInputConnection ?: return false
        ic.commitText(text, 1)
        inputGeneration++
        clearOneShotShift()
        return true
    }

    private fun onLetterKeyDown(letter: LetterKey, pointerId: Int) {
        if (ctrlActive) {
            ctrlActive = false
            updateCtrlState()
            // Ctrl+letter is a shortcut, not typed text: suppress the
            // long-press symbol replacement for this pointer.
            commitGenerationByPointer.put(pointerId, CTRL_SUPPRESSED_GENERATION)
            sendCtrlLetter(letter.base)
            return
        }
        val ic = currentInputConnection ?: return
        val upper = shiftState != ShiftState.OFF
        ic.commitText(if (upper) letter.upperText else letter.lowerText, 1)
        inputGeneration++
        commitGenerationByPointer.put(pointerId, inputGeneration)
        longPressSecondaryByPointer.put(pointerId, upper)

        if (shiftState == ShiftState.SHIFT_ONCE) {
            shiftState = ShiftState.OFF
            lastShiftTapTime = 0L
            updateShiftState()
        }
    }

    private fun commitLongPressSymbol(symbol: String) {
        val ic = currentInputConnection ?: return
        // The base letter was never committed (the per-pointer press in
        // DevKeyboardView only calls onKeyUp when no long press fired), so
        // send exactly one symbol - no deleteSurroundingText needed, which
        // is unreliable in terminals like Termux.
        ic.commitText(symbol, 1)
        inputGeneration++
        clearOneShotShift()
    }

    private fun replaceLastCommitWithText(
        replacement: String,
        commitGeneration: Long
    ) {
        val ic = currentInputConnection ?: return
        // Letters and numbers commit on ACTION_DOWN for instant response; a
        // long press swaps that just-typed character for the symbol or
        // superscript atomically. Only delete when this IME has not performed
        // any other text/selection action since the commit (multi-touch
        // typing, backspace, cursor arrow, etc.); otherwise a blind
        // deleteSurroundingText could remove an unrelated character.
        if (commitGeneration >= 0L && commitGeneration == inputGeneration) {
            ic.beginBatchEdit()
            try {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(replacement, 1)
            } finally {
                ic.endBatchEdit()
            }
        } else {
            ic.commitText(replacement, 1)
        }
        inputGeneration++
    }

    private fun sendCtrlLetter(letter: Char) {
        val ic = currentInputConnection ?: return
        val keyCode = KeyEvent.KEYCODE_A + (letter.uppercaseChar() - 'A')
        val metaState = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(
            KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState)
        )
        ic.sendKeyEvent(
            KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, metaState)
        )
        inputGeneration++
    }

    private fun sendCtrlShortcut(keyCode: Int) {
        clearCtrl()
        clearOneShotShift()
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        val metaState = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        ic.sendKeyEvent(
            KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState)
        )
        ic.sendKeyEvent(
            KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, metaState)
        )
        inputGeneration++
    }

    private fun sendSpecialKey(keyCode: Int) {
        clearCtrl()
        clearOneShotShift()
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        inputGeneration++
    }

    private fun sendEnterOrDefaultAction() {
        clearCtrl()
        clearOneShotShift()
        // Dialpad "Enter / Selesai": trigger the editor's IME action (Done,
        // Next, Search, ...) when the field defines one, otherwise send a
        // plain Enter key event.
        if (sendDefaultEditorAction(true)) {
            inputGeneration++
        } else {
            sendSpecialKey(KeyEvent.KEYCODE_ENTER)
        }
    }
    private fun performCopy() {
        clearCtrl()
        clearOneShotShift()
        val ic = currentInputConnection
        val selectedText = ic?.getSelectedText(0)
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        if (!selectedText.isNullOrEmpty() && clipboard != null) {
            try {
                val clip = android.content.ClipData.newPlainText("dKey", selectedText)
                clipboard.setPrimaryClip(clip)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        } else {
            sendCtrlShortcut(KeyEvent.KEYCODE_C)
        }
    }

    private fun performPaste() {
        clearCtrl()
        clearOneShotShift()
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        val ic = currentInputConnection
        if (clipboard != null && ic != null) {
            try {
                val clip = clipboard.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    val text = clip.getItemAt(0)?.coerceToText(this)?.toString()
                    if (!text.isNullOrEmpty()) {
                        ic.commitText(text, 1)
                        inputGeneration++
                        return
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        sendCtrlShortcut(KeyEvent.KEYCODE_V)
    }

    private fun sendCursorKey(keyCode: Int) {
        clearCtrl()
        // One-shot Shift applies to this arrow and then clears; sticky Shift
        // (Sft double-tap/long-press) stays active for repeated selection.
        val selecting = shiftSelectActive
        val consumeOneShot = shiftState == ShiftState.SHIFT_ONCE
        if (consumeOneShot) {
            shiftState = ShiftState.OFF
            lastShiftTapTime = 0L
            updateShiftState()
        }
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        if (selecting) {
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0))
        } else {
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        }
        inputGeneration++
    }

    private fun deleteBackward() {
        clearCtrl()
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            inputGeneration++
            return
        }
        val before = ic.getTextBeforeCursor(GRAPHEME_LOOKBEHIND_CHARS, 0)?.toString()
        if (before.isNullOrEmpty()) {
            ic.deleteSurroundingText(1, 0)
            inputGeneration++
            return
        }
        graphemeIterator.setText(before)
        val end = graphemeIterator.last()
        val start = graphemeIterator.previous()
        val count = (end - start).coerceAtLeast(1)
        ic.deleteSurroundingText(count, 0)
        inputGeneration++
    }

    private fun updateShiftState(force: Boolean = false) {
        if (!::shiftButton.isInitialized) return
        val upper = shiftState != ShiftState.OFF
        if (force || renderedShiftState != shiftState) {
            renderedShiftState = shiftState
            updateShiftButtonVisual(upper)
            updateSftButtonVisual()
        }
        if (force || renderedUpper != upper) {
            renderedUpper = upper
            for (key in letterKeys) {
                val view = key.view
                view.text = if (upper) key.upperText else key.lowerText
                if (view is SymbolHintButton) {
                    val hint = if (upper) key.secondarySymbol else key.primarySymbol
                    if (view.hintText != hint) {
                        view.hintText = hint
                    }
                }
            }
        }
    }

    private fun updateShiftButtonVisual(upper: Boolean) {
        shiftButton.isSelected = upper
        val glyph = if (shiftState == ShiftState.CAPS_LOCK) "⇪" else "⇧"
        if (shiftButton.text.toString() != glyph) {
            shiftButton.text = glyph
        }
        val description = when (shiftState) {
            ShiftState.OFF -> shiftDescOff
            ShiftState.SHIFT_ONCE -> shiftDescOnce
            ShiftState.CAPS_LOCK -> shiftDescCaps
        }
        if (shiftButton.contentDescription?.toString() != description) {
            shiftButton.contentDescription = description
        }
        // Active states use white on the selected blue key background; the
        // different glyph and accessible label distinguish one-shot from lock.
        val textColor = if (upper) shiftTextColorOn else shiftTextColorOff
        if (shiftButton.currentTextColor != textColor) {
            shiftButton.setTextColor(textColor)
        }
        // Fake bold changes only the paint, avoiding TextView.setTypeface()
        // which calls requestLayout() on the whole keyboard root every time
        // Shift / Caps Lock toggles.
        shiftButton.paint.isFakeBoldText = upper
        shiftButton.invalidate()
    }

    /**
     * Visual state for the Sft key:
     *  - "Sft"  : normal letter page, shift off
     *  - "⇧"    : one-shot shift active (blue/selected)
     *  - "⇪"    : sticky / locked shift active (blue/selected)
     *  - "ABC"  : symbol page is showing, tap again to return to letters
     */
    private fun updateSftButtonVisual() {
        if (!::shiftSelectButton.isInitialized) return
        val upper = shiftState != ShiftState.OFF
        val onSymbols = isSymbolPageVisible
        val label = when {
            onSymbols -> "ABC"
            shiftState == ShiftState.CAPS_LOCK -> "⇪"
            upper -> "⇧"
            else -> "Sft"
        }
        val selected = onSymbols || upper
        if (shiftSelectButton.text.toString() != label) {
            shiftSelectButton.text = label
        }
        if (shiftSelectButton.isSelected != selected) {
            shiftSelectButton.isSelected = selected
        }
        val textColor = if (selected) shiftTextColorOn else shiftTextColorOff
        if (shiftSelectButton.currentTextColor != textColor) {
            shiftSelectButton.setTextColor(textColor)
        }
        shiftSelectButton.paint.isFakeBoldText = selected
        shiftSelectButton.invalidate()
    }

    /**
     * Shift / Caps Lock (⇧ key):
     *  - 1x tap: Shift sekali (berlaku untuk huruf berikutnya saja)
     *  - 2x tap cepat: Caps Lock sampai ditekan lagi
     *  - tap saat Caps Lock aktif: matikan
     */
    private fun onShiftKey() {
        val now = SystemClock.uptimeMillis()
        if (shiftState == ShiftState.CAPS_LOCK) {
            shiftState = ShiftState.OFF
            lastShiftTapTime = 0L
        } else {
            val doubleTap = lastShiftTapTime != 0L &&
                now - lastShiftTapTime <= SHIFT_DOUBLE_TAP_MS
            shiftState = when {
                doubleTap -> ShiftState.CAPS_LOCK
                shiftState == ShiftState.SHIFT_ONCE -> ShiftState.OFF
                else -> ShiftState.SHIFT_ONCE
            }
            lastShiftTapTime = if (doubleTap || shiftState == ShiftState.OFF) 0L else now
        }
        updateShiftState()
    }

    /**
     * Sft key:
     *  - 1x tap: toggle the ?123 symbol page
     *  - 2x tap within SHIFT_DOUBLE_TAP_MS or long press: toggle sticky
     *    Shift (uppercase + Shift+arrows selection for editors/Termux)
     */
    private fun onSftKeyTap() {
        if (isNumpadMode) return
        val now = SystemClock.uptimeMillis()
        val doubleTap = lastSftTapTime != 0L &&
            now - lastSftTapTime <= SHIFT_DOUBLE_TAP_MS
        if (doubleTap) {
            lastSftTapTime = 0L
            // The first tap already toggled the page; a double tap should end
            // on the letter page with sticky Shift toggled instead.
            if (isSymbolPageVisible) {
                setSymbolPageVisible(false)
            }
            toggleStickyShift()
        } else {
            lastSftTapTime = now
            setSymbolPageVisible(!isSymbolPageVisible)
        }
    }

    private fun toggleStickyShift() {
        val turnOn = shiftState != ShiftState.CAPS_LOCK
        shiftState = if (turnOn) ShiftState.CAPS_LOCK else ShiftState.OFF
        lastShiftTapTime = 0L
        if (turnOn && isSymbolPageVisible) {
            setSymbolPageVisible(false)
        }
        updateShiftState()
    }

    private fun toggleCtrl() {
        ctrlActive = !ctrlActive
        updateCtrlState()
    }

    private fun updateCtrlState() {
        if (!::ctrlButton.isInitialized) return
        ctrlButton.isSelected = ctrlActive
    }

    private fun clearCtrl() {
        if (ctrlActive) {
            ctrlActive = false
            updateCtrlState()
        }
    }

    private fun clearOneShotShift() {
        if (shiftState == ShiftState.SHIFT_ONCE) {
            shiftState = ShiftState.OFF
            // A letter in between two taps resets the double-tap window.
            lastShiftTapTime = 0L
            updateShiftState()
        }
    }

    private fun openEmojiPanel() {
        if (!::emojiPanel.isInitialized || isNumpadMode || isEmojiPanelVisible) return
        clearCtrl()
        clearOneShotShift()
        resetKeyboardTouches()
        populateEmojiGrid()
        applyEmojiScale(currentKeyboardScale)
        isEmojiPanelVisible = true
        updateKeyboardViewVisibility()
    }

    private fun closeEmojiPanel() {
        if (!::emojiPanel.isInitialized || !isEmojiPanelVisible) return
        resetKeyboardTouches()
        isEmojiPanelVisible = false
        updateKeyboardViewVisibility()
    }

    private fun setSymbolPageVisible(visible: Boolean) {
        if (isNumpadMode || isSymbolPageVisible == visible) return
        // Cancel any pointer still held on the page that is about to be
        // hidden so it cannot fire a stale key-up or long-press later.
        resetKeyboardTouches()
        isSymbolPageVisible = visible
        updateKeyboardViewVisibility()
        updateSftButtonVisual()
    }

    private fun updateKeyboardViewVisibility() {
        if (!::keyboardRoot.isInitialized ||
            !::symbolPanel.isInitialized ||
            !::numpadPanel.isInitialized ||
            !::symbolBackspaceButton.isInitialized
        ) {
            return
        }
        if (isNumpadMode) {
            for (row in normalModeRows) row.visibility = View.GONE
            symbolPanel.visibility = View.GONE
            symbolBackspaceButton.visibility = View.GONE
            emojiPanel.visibility = View.GONE
            numpadPanel.visibility = View.VISIBLE
            return
        }
        numpadPanel.visibility = View.GONE
        if (isEmojiPanelVisible) {
            for (row in normalModeRows) row.visibility = View.GONE
            symbolPanel.visibility = View.GONE
            symbolBackspaceButton.visibility = View.GONE
            emojiPanel.visibility = View.VISIBLE
            return
        }
        emojiPanel.visibility = View.GONE
        for (row in normalModeRows) row.visibility = View.VISIBLE
        val showSymbols = isSymbolPageVisible
        for (row in letterRows) {
            row.visibility = if (showSymbols) View.GONE else View.VISIBLE
        }
        symbolPanel.visibility = if (showSymbols) View.VISIBLE else View.GONE
        symbolBackspaceButton.visibility = if (showSymbols) View.VISIBLE else View.GONE
    }

    private fun applyInputTypeMode(info: EditorInfo?) {
        val inputType = info?.inputType ?: 0
        val inputClass = inputType and EditorInfo.TYPE_MASK_CLASS
        val variation = inputType and EditorInfo.TYPE_MASK_VARIATION
        val numpadMode = inputClass == EditorInfo.TYPE_CLASS_NUMBER ||
            inputClass == EditorInfo.TYPE_CLASS_PHONE
        val passwordInput = inputClass == EditorInfo.TYPE_CLASS_TEXT && (
            variation == EditorInfo.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD
            )
        val numberPassword = inputClass == EditorInfo.TYPE_CLASS_NUMBER &&
            variation == EditorInfo.TYPE_NUMBER_VARIATION_PASSWORD
        isNumpadMode = numpadMode
        if (numpadMode) {
            isEmojiPanelVisible = false
            isSymbolPageVisible = false
        }
        if (passwordInput || numberPassword) {
            // No candidate strip, extracted-text preview or personalized
            // learning on password fields; the keyboard never stores input.
            // Alphanumeric password fields keep the normal QWERTY layout.
            info?.let {
                it.imeOptions = it.imeOptions or
                    EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                    EditorInfo.IME_FLAG_NO_EXTRACT_UI
            }
            setCandidatesViewShown(false)
            setExtractViewShown(false)
        }
        if (::keyboardRoot.isInitialized) {
            updateKeyboardViewVisibility()
            updateSftButtonVisual()
        }
    }

    override fun onCreateCandidatesView(): View? = null

    private fun applyKeyboardScalePreference(force: Boolean = false) {
        applyKeyboardScale(cachedKeyboardScale, force)
    }

    private fun applyKeyboardScale(scale: Float, force: Boolean = false) {
        if (hasAppliedScale && !force && currentKeyboardScale == scale) return
        currentKeyboardScale = scale
        hasAppliedScale = true
        var layoutChanged = false
        for (row in keyboardRows) {
            val params = row.view.layoutParams
            val newHeight = (row.baseHeightPx * scale).roundToInt().coerceAtLeast(1)
            if (params.height != newHeight) {
                params.height = newHeight
                row.view.layoutParams = params
                layoutChanged = true
            }
        }
        for (metric in keyTextMetrics) {
            val newSize = metric.baseTextSizePx * scale
            if (abs(metric.view.textSize - newSize) > 0.01f) {
                metric.view.setTextSize(TypedValue.COMPLEX_UNIT_PX, newSize)
            }
        }
        applyEmojiScale(scale)
        // Only ask for a layout pass when a scale value actually changed.
        if (layoutChanged && ::keyboardRoot.isInitialized) {
            keyboardRoot.requestLayout()
        }
    }

    private fun applyEmojiScale(scale: Float) {
        if (::emojiPanel.isInitialized && emojiPanelBaseHeightPx > 0) {
            val params = emojiPanel.layoutParams
            val newHeight = (emojiPanelBaseHeightPx * scale).roundToInt().coerceAtLeast(1)
            if (params.height != newHeight) {
                params.height = newHeight
                emojiPanel.layoutParams = params
            }
        }
        if (emojiCellBaseHeightPx <= 0) return
        if (appliedEmojiScale == scale) return
        appliedEmojiScale = scale
        val cellHeight = (emojiCellBaseHeightPx * scale).roundToInt().coerceAtLeast(1)
        val cellTextSizeSp = EMOJI_TEXT_SIZE_SP * scale
        val targetTextPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            cellTextSizeSp,
            resources.displayMetrics
        )
        var cellsLayoutChanged = false
        for (cell in emojiCells) {
            if (abs(cell.textSize - targetTextPx) > 0.01f) {
                cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, cellTextSizeSp)
            }
            val params = cell.layoutParams
            if (params.height != cellHeight) {
                params.height = cellHeight
                cellsLayoutChanged = true
            }
        }
        if (cellsLayoutChanged && emojiGridPopulated) {
            emojiGrid.requestLayout()
        }
    }

    companion object {
        private const val NO_COMMIT_GENERATION = -1L
        private const val CTRL_SUPPRESSED_GENERATION = -2L
        private const val REPEAT_DELAY_MS = 400L
        private const val REPEAT_INTERVAL_MS = 55L
        private const val LONG_PRESS_DELAY_MS = 380L
        private const val SHIFT_HOLD_DELAY_MS = 500L
        private const val SHIFT_DOUBLE_TAP_MS = 300L
        private const val EMOJI_PANEL_BASE_HEIGHT_DP = 260f
        private const val EMOJI_CELL_HEIGHT_DP = 44f
        private const val EMOJI_CELL_MARGIN_DP = 2f
        private const val EMOJI_TEXT_SIZE_SP = 24f
        private const val GRAPHEME_LOOKBEHIND_CHARS = 64

        // Long-press superscript variants for the permanent number row.
        private val NUMBER_SUPERSCRIPTS = mapOf(
            '1' to "¹",
            '2' to "²",
            '3' to "³",
            '4' to "⁴",
            '5' to "⁵",
            '6' to "⁶",
            '7' to "⁷",
            '8' to "⁸",
            '9' to "⁹",
            '0' to "⁰"
        )

        // Long-press symbol mapping for each letter key.
        // QWERTY row keeps the original coding symbols (two-char pairs:
        // primary = long-press, secondary = Shift + long-press).
        private val LETTER_SYMBOLS = mapOf(
            'q' to "{}",
            'w' to "[]",
            'e' to "<>",
            'r' to "()",
            't' to "/",
            'y' to "\\",
            'u' to "|",
            'i' to "~",
            'o' to "`",
            'p' to "@",
            'a' to "@",
            's' to "#",
            'd' to "$",
            'f' to "_",
            'g' to "&",
            'h' to "-",
            'j' to "+",
            'k' to "(",
            'l' to ")",
            'z' to "*",
            'x' to "\"",
            'c' to "'",
            'v' to ":",
            'b' to ";",
            'n' to "!",
            'm' to "?"
        )

        private val EMOJIS = arrayOf(
            // Wajah / ekspresi
            "😀", "😃", "😄", "😁", "😆", "😅", "😂", "🤣",
            "😊", "😇", "🙂", "😉", "😍", "🥰", "😘", "😋",
            "😜", "🤪", "🤔", "🤩", "😎", "🥳", "😢", "😭",
            // Tangan / gestur
            "👍", "👎", "👌", "✌️", "🤞", "🤟", "🤘", "👏",
            "🙌", "🙏", "💪", "👋", "🤝", "👊", "✊", "🖐️",
            // Hati / cinta
            "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍",
            "💔", "💖", "💗", "💕",
            // Simbol / centang
            "✅", "❌", "⚠️", "❗", "❓", "⭐", "✨", "💯",
            "🎉", "🎊", "💡", "🔔", "🔒", "🔥",
            // Benda / teknologi
            "📱", "💻", "⌨️", "🖥️", "📷", "🎧", "🎵", "🎮",
            "🚀", "✈️", "🚗", "🏠", "📚", "📝", "📌", "📎",
            // Alam / makanan / hewan
            "☀️", "🌙", "🌟", "🌈", "☁️", "🌧️", "❄️", "⚡",
            "🌊", "🌸", "🌹", "🌻", "🍀", "🍎", "🍊", "🍋",
            "🍉", "🍇", "🍓", "🍕", "🍔", "🍟", "🍜", "🍰",
            "☕", "🍺", "🐶", "🐱", "🐼", "🐧"
        )
    }
}
