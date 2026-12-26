package com.venomcoeg.devkey

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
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

    private var shiftTextColorOn = 0
    private var shiftTextColorOff = 0
    private var shiftDescOff = ""
    private var shiftDescOnce = ""
    private var shiftDescCaps = ""

    private val letterKeys = mutableListOf<LetterKey>()
    private val keyboardRows = mutableListOf<KeyboardRow>()
    private val keyTextMetrics = mutableListOf<KeyTextMetric>()
    private val normalModeRows = mutableListOf<View>()
    private val emojiCells = mutableListOf<TextView>()

    private val letterKeyByView = HashMap<View, LetterKey>()
    private val charTextByView = HashMap<View, String>()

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
    private var shiftSelectActive = false
    private var ctrlActive = false
    private var isEmojiPanelVisible = false

    private var renderedShiftState: ShiftState? = null
    private var renderedUpper: Boolean? = null

    private var lastShiftTapTime = 0L

    override fun onCreate() {
        super.onCreate()
        prefs = applicationContext.getSharedPreferences(DevKeyPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        cachedKeyboardScale = readKeyboardScalePreference()
        prefs.registerOnSharedPreferenceChangeListener(preferenceChangeListener)
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard_view, null)
        bindKeyboard(view)
        applyKeyboardScalePreference(force = true)
        rememberDisplayGeometry()
        updateShiftState(force = true)
        updateShiftSelectState()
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
        shiftSelectActive = false
        ctrlActive = false
        if (::shiftButton.isInitialized) {
            updateShiftState()
            updateShiftSelectState()
            updateCtrlState()
        }
        if (::emojiPanel.isInitialized && isEmojiPanelVisible) {
            closeEmojiPanel()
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
        when (key.id) {
            R.id.key_copy -> performCopy()
            R.id.key_paste -> performPaste()
            R.id.key_backspace, R.id.emoji_backspace_button -> deleteBackward()
            R.id.key_cursor_left -> sendCursorKey(KeyEvent.KEYCODE_DPAD_LEFT)
            R.id.key_cursor_up -> sendCursorKey(KeyEvent.KEYCODE_DPAD_UP)
            R.id.key_cursor_down -> sendCursorKey(KeyEvent.KEYCODE_DPAD_DOWN)
            R.id.key_cursor_right -> sendCursorKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            R.id.key_space -> onCharacterKey(" ")
            // These keys act on release (or long press); key_shift_select also
            // carries tag "char", so it must be excluded from the char path.
            R.id.key_shift, R.id.key_shift_select, R.id.key_ctrl,
            R.id.key_enter, R.id.key_toggle_emoji, R.id.emoji_abc_button -> Unit
            else -> {
                val text = charTextByView[key]
                if (text != null) {
                    onCharacterKey(text)
                }
            }
        }
    }

    override fun onKeyUp(key: View, pointerId: Int) {
        when (key.id) {
            R.id.key_shift -> onShiftKey()
            R.id.key_shift_select -> toggleShiftSelect()
            R.id.key_ctrl -> toggleCtrl()
            R.id.key_enter -> sendSpecialKey(KeyEvent.KEYCODE_ENTER)
            R.id.key_toggle_emoji -> openEmojiPanel()
            R.id.emoji_abc_button -> closeEmojiPanel()
            else -> {
                val letter = letterKeyByView[key] ?: return
                onLetterKey(letter)
            }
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
        val letter = letterKeyByView[key] ?: return false
        if (ctrlActive) return false
        val useSecondary = shiftState != ShiftState.OFF
        val symbol = if (useSecondary) letter.secondarySymbol else letter.primarySymbol
        if (symbol.isEmpty()) return false
        // The base letter is only committed on release, so a long press emits
        // the symbol alone and terminals never see the base letter.
        commitLongPressSymbol(symbol)
        key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        return true
    }

    override fun onKeyRepeat(key: View, pointerId: Int) {
        if (key.id == R.id.key_backspace || key.id == R.id.emoji_backspace_button) {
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
        isEmojiPanelVisible = false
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
        val rootGroup = root as? ViewGroup
        if (rootGroup != null) {
            for (index in 0 until rootGroup.childCount) {
                val child = rootGroup.getChildAt(index)
                if (child.id != R.id.emoji_panel) {
                    normalModeRows.add(child)
                }
            }
        }

        letterKeys.clear()
        letterKeyByView.clear()
        charTextByView.clear()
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
                    keyboardView.registerKey(key)
                    key.setOnClickListener { toggleShiftSelect() }
                }
                R.id.key_ctrl -> {
                    keyboardView.registerKey(key)
                    key.setOnClickListener { toggleCtrl() }
                }
                R.id.key_copy, R.id.key_paste -> {
                    keyboardView.registerKey(key)
                }
                R.id.key_backspace, R.id.emoji_backspace_button -> {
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
                            charTextByView[key] = key.text.toString()
                            keyboardView.registerKey(key)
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
            val height = child.layoutParams?.height ?: 0
            if (child is ViewGroup && height > 0) {
                keyboardRows.add(KeyboardRow(child, height))
            }
        }
    }

    private fun onCharacterKey(text: String) {
        clearCtrl()
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        clearOneShotShift()
    }

    private fun onLetterKey(letter: LetterKey): Boolean {
        if (ctrlActive) {
            ctrlActive = false
            updateCtrlState()
            sendCtrlLetter(letter.base)
            return false
        }

        val ic = currentInputConnection ?: return false
        val text = if (shiftState == ShiftState.OFF) {
            letter.lowerText
        } else {
            letter.upperText
        }
        ic.commitText(text, 1)

        if (shiftState == ShiftState.SHIFT_ONCE) {
            shiftState = ShiftState.OFF
            lastShiftTapTime = 0L
            updateShiftState()
        }
        return true
    }

    private fun commitLongPressSymbol(symbol: String) {
        val ic = currentInputConnection ?: return
        // The base letter was never committed (the per-pointer press in
        // DevKeyboardView only calls onKeyUp when no long press fired), so
        // send exactly one symbol - no deleteSurroundingText needed, which
        // is unreliable in terminals like Termux.
        ic.commitText(symbol, 1)
        clearOneShotShift()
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
    }

    private fun sendSpecialKey(keyCode: Int) {
        clearCtrl()
        clearOneShotShift()
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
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
        clearOneShotShift()
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        if (shiftSelectActive) {
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0))
        } else {
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        }
    }

    private fun deleteBackward() {
        clearCtrl()
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }
        val before = ic.getTextBeforeCursor(GRAPHEME_LOOKBEHIND_CHARS, 0)?.toString()
        if (before.isNullOrEmpty()) {
            ic.deleteSurroundingText(1, 0)
            return
        }
        graphemeIterator.setText(before)
        val end = graphemeIterator.last()
        val start = graphemeIterator.previous()
        val count = (end - start).coerceAtLeast(1)
        ic.deleteSurroundingText(count, 0)
    }

    private fun updateShiftState(force: Boolean = false) {
        if (!::shiftButton.isInitialized) return
        val upper = shiftState != ShiftState.OFF
        if (force || renderedShiftState != shiftState) {
            renderedShiftState = shiftState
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
        if (force || renderedUpper != upper) {
            renderedUpper = upper
            for (key in letterKeys) {
                val view = key.view
                view.text = if (upper) key.upperText else key.lowerText
                // The hint must show exactly the symbol a long-press would send
                // in the current shift state (never a different character).
                if (view is SymbolHintButton) {
                    val hint = if (upper) key.secondarySymbol else key.primarySymbol
                    if (view.hintText != hint) {
                        view.hintText = hint
                    }
                }
            }
        }
    }

    /**
     * Shift / Caps Lock:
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

    private fun toggleShiftSelect() {
        shiftSelectActive = !shiftSelectActive
        updateShiftSelectState()
    }

    private fun updateShiftSelectState() {
        if (!::shiftSelectButton.isInitialized) return
        shiftSelectButton.isSelected = shiftSelectActive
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
        if (!::emojiPanel.isInitialized || isEmojiPanelVisible) return
        clearCtrl()
        clearOneShotShift()
        resetKeyboardTouches()
        populateEmojiGrid()
        applyEmojiScale(currentKeyboardScale)
        isEmojiPanelVisible = true
        for (row in normalModeRows) {
            row.visibility = View.GONE
        }
        emojiPanel.visibility = View.VISIBLE
        // Visibility changes already schedule the single needed layout pass.
    }

    private fun closeEmojiPanel() {
        if (!::emojiPanel.isInitialized || !isEmojiPanelVisible) return
        resetKeyboardTouches()
        isEmojiPanelVisible = false
        emojiPanel.visibility = View.GONE
        restoreNormalRowsVisibility()
    }

    private fun restoreNormalRowsVisibility() {
        for (row in normalModeRows) {
            row.visibility = View.VISIBLE
        }
    }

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

        // Long-press symbol mapping for each letter key.
        // Two-symbol keys: primary = long-press, secondary = Shift + long-press.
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
            'a' to "#",
            's' to "$",
            'd' to "%",
            'f' to "&",
            'g' to "*",
            'h' to "!",
            'j' to "?",
            'k' to ":",
            'l' to ";",
            'z' to "\"",
            'x' to "'",
            'c' to "-",
            'v' to "_",
            'b' to "+",
            'n' to "=",
            'm' to "^"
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
