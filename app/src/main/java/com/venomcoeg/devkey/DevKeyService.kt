package com.venomcoeg.devkey

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.GridLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.roundToInt

object DevKeyPrefs {
    const val PREFS_NAME = "devkey_prefs"
    const val KEY_KEYBOARD_HEIGHT_SCALE = "keyboard_height_scale"
    const val DEFAULT_KEYBOARD_HEIGHT_SCALE = 1.0f
    const val MIN_KEYBOARD_HEIGHT_SCALE = 0.75f
    const val MAX_KEYBOARD_HEIGHT_SCALE = 1.30f
}

class DevKeyService : InputMethodService() {

    private enum class ShiftState { OFF, SHIFT_ONCE, CAPS_LOCK }

    private data class LetterKey(val view: Button, val base: Char)
    private data class KeyboardRow(val view: View, val baseHeightPx: Int)
    private data class KeyTextMetric(val view: Button, val baseTextSizePx: Float)

    private val repeatHandler = Handler(Looper.getMainLooper())
    private val longPressHandler = Handler(Looper.getMainLooper())

    private val repeatRunnable = object : Runnable {
        override fun run() {
            if (!backspaceRepeating) return
            deleteBackward()
            repeatHandler.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    private val longPressRunnable = object : Runnable {
        override fun run() {
            val symbol = pendingLongPressSymbol ?: return
            val view = pendingLongPressView
            pendingLongPressSymbol = null
            pendingLongPressView = null
            // The letter itself was never committed: only the symbol is sent.
            longPressFired = true
            commitLongPressSymbol(symbol)
            view?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private val shiftHoldRunnable = object : Runnable {
        override fun run() {
            shiftLongPressFired = true
            lastShiftTapTime = 0L
            shiftState = if (shiftState == ShiftState.CAPS_LOCK) {
                ShiftState.OFF
            } else {
                ShiftState.CAPS_LOCK
            }
            updateShiftState()
            if (::shiftButton.isInitialized) {
                shiftButton.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }
    }

    private val prefs: SharedPreferences by lazy {
        applicationContext.getSharedPreferences(DevKeyPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    }

    private lateinit var keyboardRoot: View
    private lateinit var emojiPanel: View
    private lateinit var emojiGrid: GridLayout
    private lateinit var shiftButton: Button
    private lateinit var shiftSelectButton: Button
    private lateinit var ctrlButton: Button

    private val letterKeys = mutableListOf<LetterKey>()
    private val keyboardRows = mutableListOf<KeyboardRow>()
    private val keyTextMetrics = mutableListOf<KeyTextMetric>()
    private val normalModeRows = mutableListOf<View>()
    private val emojiCells = mutableListOf<TextView>()

    private var emojiPanelBaseHeightPx = 0
    private var emojiCellBaseHeightPx = 0
    private var currentKeyboardScale = DevKeyPrefs.DEFAULT_KEYBOARD_HEIGHT_SCALE

    private var shiftState = ShiftState.OFF
    private var shiftSelectActive = false
    private var ctrlActive = false
    private var backspaceRepeating = false
    private var isEmojiPanelVisible = false

    private var pendingLongPressSymbol: String? = null
    private var pendingLongPressView: View? = null
    private var longPressFired = false
    private var shiftLongPressFired = false

    private var lastShiftTapTime = 0L

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard_view, null)
        bindKeyboard(view)
        applyKeyboardScalePreference()
        updateShiftState()
        updateShiftSelectState()
        updateCtrlState()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        stopBackspaceRepeat()
        cancelLongPressSymbol()
        cancelShiftHold()
        shiftState = ShiftState.OFF
        lastShiftTapTime = 0L
        shiftSelectActive = false
        ctrlActive = false
        updateShiftState()
        updateShiftSelectState()
        updateCtrlState()
        if (::emojiPanel.isInitialized) {
            closeEmojiPanel()
        }
        if (::keyboardRoot.isInitialized) {
            applyKeyboardScalePreference()
        }
    }

    override fun onFinishInput() {
        stopBackspaceRepeat()
        cancelLongPressSymbol()
        cancelShiftHold()
        if (::emojiPanel.isInitialized) {
            closeEmojiPanel()
        }
        super.onFinishInput()
    }

    override fun onDestroy() {
        stopBackspaceRepeat()
        cancelLongPressSymbol()
        cancelShiftHold()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun bindKeyboard(root: View) {
        stopBackspaceRepeat()
        cancelLongPressSymbol()
        cancelShiftHold()
        keyboardRoot = root
        emojiPanel = root.findViewById(R.id.emoji_panel)
        emojiGrid = root.findViewById(R.id.emoji_grid)
        shiftButton = root.findViewById(R.id.key_shift)
        shiftSelectButton = root.findViewById(R.id.key_shift_select)
        ctrlButton = root.findViewById(R.id.key_ctrl)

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
        keyboardRows.clear()
        keyTextMetrics.clear()
        val keys = mutableListOf<Button>()
        collectButtons(root, keys)
        for (key in keys) {
            keyTextMetrics.add(KeyTextMetric(key, key.textSize))
        }
        collectKeyboardRows(root)
        populateEmojiGrid()

        for (key in keys) {
            key.isHapticFeedbackEnabled = true
            when (key.id) {
                R.id.key_shift -> key.setOnTouchListener { _, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            cancelShiftHold()
                            longPressHandler.postDelayed(shiftHoldRunnable, SHIFT_HOLD_DELAY_MS)
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            longPressHandler.removeCallbacks(shiftHoldRunnable)
                            if (!shiftLongPressFired) onShiftKey()
                            shiftLongPressFired = false
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            cancelShiftHold()
                            true
                        }
                        else -> true
                    }
                }
                R.id.key_shift_select -> key.setOnClickListener { toggleShiftSelect() }
                R.id.key_ctrl -> key.setOnClickListener { toggleCtrl() }
                R.id.key_copy -> bindDownAction(key) {
                    performCopy()
                }
                R.id.key_paste -> bindDownAction(key) {
                    performPaste()
                }
                R.id.key_backspace, R.id.emoji_backspace_button -> {
                    key.setOnTouchListener { _, event ->
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                startBackspaceRepeat()
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                stopBackspaceRepeat()
                                true
                            }
                            else -> false
                        }
                    }
                }
                R.id.emoji_abc_button -> key.setOnClickListener { closeEmojiPanel() }
                R.id.key_toggle_emoji -> key.setOnClickListener { openEmojiPanel() }
                R.id.key_enter -> key.setOnClickListener {
                    sendSpecialKey(KeyEvent.KEYCODE_ENTER)
                }
                R.id.key_space -> key.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        onCharacterKey(" ")
                    }
                    false
                }
                else -> {
                    when (key.tag as? String) {
                        "letter" -> {
                            val base = key.text.toString().lowercase(Locale.ROOT).firstOrNull()
                            if (base != null) {
                                letterKeys.add(LetterKey(key, base))
                                if (key is SymbolHintButton) {
                                    key.hintText = LETTER_SYMBOLS[base] ?: ""
                                }
                                key.isLongClickable = false
                                key.setOnTouchListener { view, event ->
                                    when (event.actionMasked) {
                                        MotionEvent.ACTION_DOWN -> {
                                            cancelLongPressSymbol()
                                            longPressFired = false
                                            val useSecondary = shiftState != ShiftState.OFF
                                            val symbol = symbolForLetter(base, useSecondary)
                                            // Defer every letter (including Ctrl+letter) until
                                            // release. If the hold timer fires, only the symbol
                                            // is committed; terminals never see the base letter.
                                            if (!ctrlActive && symbol != null) {
                                                scheduleLongPressSymbol(view, symbol)
                                            }
                                            true
                                        }
                                        MotionEvent.ACTION_UP -> {
                                            cancelLongPressSymbol()
                                            if (!longPressFired) onLetterKey(base)
                                            longPressFired = false
                                            true
                                        }
                                        MotionEvent.ACTION_CANCEL -> {
                                            cancelLongPressSymbol()
                                            longPressFired = false
                                            true
                                        }
                                        else -> true
                                    }
                                }
                            }
                        }
                        "char" -> key.setOnTouchListener { _, event ->
                            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                                onCharacterKey(key.text.toString())
                            }
                            false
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
        val cursorActions = listOf(
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_RIGHT
        )
        for (i in cursorButtons.indices) {
            val btn = cursorButtons[i]
            val keyCode = cursorActions[i]
            btn.isHapticFeedbackEnabled = true
            btn.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    sendCursorKey(keyCode)
                }
                false
            }
        }
    }

    private fun bindDownAction(key: Button, action: () -> Unit) {
        key.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                action()
            }
            false
        }
    }

    private fun populateEmojiGrid() {
        emojiGrid.removeAllViews()
        emojiCells.clear()

        val density = resources.displayMetrics.density
        val margin = (EMOJI_CELL_MARGIN_DP * density).roundToInt().coerceAtLeast(0)
        val textColor = ContextCompat.getColor(this, R.color.devkey_text_primary)
        emojiPanelBaseHeightPx = (EMOJI_PANEL_BASE_HEIGHT_DP * density).roundToInt()
        emojiCellBaseHeightPx = (EMOJI_CELL_HEIGHT_DP * density).roundToInt()

        for (emoji in EMOJIS) {
            val cell = TextView(this).apply {
                text = emoji
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, EMOJI_TEXT_SIZE_SP)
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
                height = emojiCellBaseHeightPx
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(margin, margin, margin, margin)
            }
            cell.layoutParams = params
            cell.setOnTouchListener { _, _ -> false }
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

    private fun onLetterKey(base: Char): Boolean {
        if (ctrlActive) {
            ctrlActive = false
            updateCtrlState()
            sendCtrlLetter(base)
            return false
        }

        val ic = currentInputConnection ?: return false
        val text = if (shiftState == ShiftState.OFF) {
            base.lowercaseChar().toString()
        } else {
            base.uppercaseChar().toString()
        }
        ic.commitText(text, 1)

        if (shiftState == ShiftState.SHIFT_ONCE) {
            shiftState = ShiftState.OFF
            lastShiftTapTime = 0L
            updateShiftState()
        }
        return true
    }

    private fun scheduleLongPressSymbol(view: View, symbol: String) {
        pendingLongPressView = view
        pendingLongPressSymbol = symbol
        longPressHandler.removeCallbacks(longPressRunnable)
        longPressHandler.postDelayed(longPressRunnable, LONG_PRESS_DELAY_MS)
    }

    private fun cancelLongPressSymbol() {
        pendingLongPressSymbol = null
        pendingLongPressView = null
        longPressHandler.removeCallbacks(longPressRunnable)
    }

    private fun cancelShiftHold() {
        longPressHandler.removeCallbacks(shiftHoldRunnable)
        shiftLongPressFired = false
    }

    private fun commitLongPressSymbol(symbol: String) {
        val ic = currentInputConnection ?: return
        // The base letter was never committed (see the letter touch
        // listener), so send exactly one symbol - no deleteSurroundingText
        // needed, which is unreliable in terminals like Termux.
        ic.commitText(symbol, 1)
        clearOneShotShift()
    }

    private fun symbolForLetter(base: Char, useSecondary: Boolean): String? {
        val symbols = LETTER_SYMBOLS[base] ?: return null
        return if (useSecondary && symbols.length > 1) {
            symbols.substring(1)
        } else {
            symbols.substring(0, 1)
        }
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
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(before)
        val end = iterator.last()
        val start = iterator.previous()
        val count = (end - start).coerceAtLeast(1)
        ic.deleteSurroundingText(count, 0)
    }

    private fun startBackspaceRepeat() {
        if (backspaceRepeating) return
        backspaceRepeating = true
        deleteBackward()
        repeatHandler.removeCallbacks(repeatRunnable)
        repeatHandler.postDelayed(repeatRunnable, REPEAT_DELAY_MS)
    }

    private fun stopBackspaceRepeat() {
        backspaceRepeating = false
        repeatHandler.removeCallbacks(repeatRunnable)
    }

    private fun updateShiftState() {
        if (!::shiftButton.isInitialized) return
        shiftButton.isSelected = shiftState != ShiftState.OFF
        shiftButton.text = if (shiftState == ShiftState.CAPS_LOCK) "⇪" else "⇧"
        shiftButton.contentDescription = getString(
            when (shiftState) {
                ShiftState.OFF -> R.string.shift_key_off_description
                ShiftState.SHIFT_ONCE -> R.string.shift_key_once_description
                ShiftState.CAPS_LOCK -> R.string.shift_key_caps_lock_description
            }
        )
        // Active states use white on the selected blue key background; the
        // different glyph and accessible label distinguish one-shot from lock.
        shiftButton.setTextColor(
            ContextCompat.getColor(
                this,
                if (shiftState == ShiftState.OFF) {
                    R.color.devkey_text_primary
                } else {
                    R.color.devkey_on_accent
                }
            )
        )
        shiftButton.setTypeface(
            null,
            if (shiftState == ShiftState.OFF) Typeface.NORMAL else Typeface.BOLD
        )
        val upper = shiftState != ShiftState.OFF
        for (key in letterKeys) {
            key.view.text = if (upper) {
                key.base.uppercaseChar().toString()
            } else {
                key.base.lowercaseChar().toString()
            }
            // The hint must show exactly the symbol a long-press would send
            // in the current shift state (never a different character).
            val view = key.view
            if (view is SymbolHintButton) {
                view.hintText = symbolForLetter(key.base, upper) ?: ""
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
        if (::shiftButton.isInitialized) {
            shiftButton.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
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
        stopBackspaceRepeat()
        cancelLongPressSymbol()
        isEmojiPanelVisible = true
        for (row in normalModeRows) {
            row.visibility = View.GONE
        }
        emojiPanel.visibility = View.VISIBLE
        applyEmojiScale(currentKeyboardScale)
        keyboardRoot.post { keyboardRoot.requestLayout() }
    }

    private fun closeEmojiPanel() {
        if (!::emojiPanel.isInitialized || !isEmojiPanelVisible) return
        isEmojiPanelVisible = false
        emojiPanel.visibility = View.GONE
        restoreNormalRowsVisibility()
        keyboardRoot.post { keyboardRoot.requestLayout() }
    }

    private fun restoreNormalRowsVisibility() {
        for (row in normalModeRows) {
            row.visibility = View.VISIBLE
        }
    }

    private fun applyKeyboardScalePreference() {
        val scale = prefs.getFloat(
            DevKeyPrefs.KEY_KEYBOARD_HEIGHT_SCALE,
            DevKeyPrefs.DEFAULT_KEYBOARD_HEIGHT_SCALE
        ).coerceIn(
            DevKeyPrefs.MIN_KEYBOARD_HEIGHT_SCALE,
            DevKeyPrefs.MAX_KEYBOARD_HEIGHT_SCALE
        )
        applyKeyboardScale(scale)
    }

    private fun applyKeyboardScale(scale: Float) {
        currentKeyboardScale = scale
        for (row in keyboardRows) {
            val params = row.view.layoutParams
            val newHeight = (row.baseHeightPx * scale).roundToInt().coerceAtLeast(1)
            if (params.height != newHeight) {
                params.height = newHeight
                row.view.layoutParams = params
            }
        }
        for (metric in keyTextMetrics) {
            metric.view.setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                metric.baseTextSizePx * scale
            )
        }
        applyEmojiScale(scale)
        if (::keyboardRoot.isInitialized) {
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
        val cellHeight = (emojiCellBaseHeightPx * scale).roundToInt().coerceAtLeast(1)
        for (cell in emojiCells) {
            cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, EMOJI_TEXT_SIZE_SP * scale)
            val params = cell.layoutParams
            if (params.height != cellHeight) {
                params.height = cellHeight
                cell.layoutParams = params
            }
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
