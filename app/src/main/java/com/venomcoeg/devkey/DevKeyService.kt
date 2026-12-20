package com.venomcoeg.devkey

import android.content.Context
import android.content.SharedPreferences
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
    const val KEY_SHOW_CODING_ROWS = "show_coding_rows"
    const val KEY_KEYBOARD_HEIGHT_SCALE = "keyboard_height_scale"
    const val DEFAULT_KEYBOARD_HEIGHT_SCALE = 1.0f
    const val MIN_KEYBOARD_HEIGHT_SCALE = 0.75f
    const val MAX_KEYBOARD_HEIGHT_SCALE = 1.30f
}

class DevKeyService : InputMethodService() {

    private enum class ShiftState { OFF, ONCE, LOCK }

    private data class LetterKey(val view: Button, val base: Char)
    private data class KeyboardRow(val view: View, val baseHeightPx: Int)
    private data class KeyTextMetric(val view: Button, val baseTextSizePx: Float)

    private val repeatHandler = Handler(Looper.getMainLooper())

    private val repeatRunnable = object : Runnable {
        override fun run() {
            if (!backspaceRepeating) return
            deleteBackward()
            repeatHandler.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    private val prefs: SharedPreferences by lazy {
        applicationContext.getSharedPreferences(DevKeyPrefs.PREFS_NAME, Context.MODE_PRIVATE)
    }

    private lateinit var keyboardRoot: View
    private lateinit var codingRowsContainer: View
    private lateinit var numberRow: View
    private lateinit var emojiPanel: View
    private lateinit var emojiGrid: GridLayout
    private lateinit var toggleCodingButton: Button
    private lateinit var shiftButton: Button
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
    private var ctrlActive = false
    private var backspaceRepeating = false
    private var isCodingMode = true
    private var isEmojiPanelVisible = false

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard_view, null)
        bindKeyboard(view)
        applyCodingModePreference()
        applyKeyboardScalePreference()
        updateShiftState()
        updateCtrlState()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        stopBackspaceRepeat()
        shiftState = ShiftState.OFF
        ctrlActive = false
        updateShiftState()
        updateCtrlState()
        if (::emojiPanel.isInitialized) {
            closeEmojiPanel()
        }
        if (::codingRowsContainer.isInitialized) {
            applyCodingModePreference()
        }
        if (::keyboardRoot.isInitialized) {
            applyKeyboardScalePreference()
        }
    }

    override fun onFinishInput() {
        stopBackspaceRepeat()
        if (::emojiPanel.isInitialized) {
            closeEmojiPanel()
        }
        super.onFinishInput()
    }

    override fun onDestroy() {
        stopBackspaceRepeat()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun bindKeyboard(root: View) {
        stopBackspaceRepeat()
        keyboardRoot = root
        codingRowsContainer = root.findViewById(R.id.coding_rows_container)
        numberRow = root.findViewById(R.id.number_row)
        emojiPanel = root.findViewById(R.id.emoji_panel)
        emojiGrid = root.findViewById(R.id.emoji_grid)
        toggleCodingButton = root.findViewById(R.id.key_toggle_coding)
        shiftButton = root.findViewById(R.id.key_shift)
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
                R.id.key_shift -> key.setOnClickListener { toggleShift() }
                R.id.key_ctrl -> key.setOnClickListener { toggleCtrl() }
                R.id.key_backspace, R.id.emoji_backspace_button -> Unit
                R.id.emoji_abc_button -> key.setOnClickListener { closeEmojiPanel() }
                R.id.key_toggle_emoji -> key.setOnClickListener { openEmojiPanel() }
                R.id.key_escape -> key.setOnClickListener {
                    sendSpecialKey(KeyEvent.KEYCODE_ESCAPE)
                }
                R.id.key_tab -> key.setOnClickListener {
                    sendSpecialKey(KeyEvent.KEYCODE_TAB)
                }
                R.id.key_enter -> key.setOnClickListener {
                    sendSpecialKey(KeyEvent.KEYCODE_ENTER)
                }
                R.id.key_space -> key.setOnClickListener {
                    onCharacterKey(" ")
                }
                R.id.key_toggle_coding -> key.setOnClickListener {
                    toggleCodingRows()
                }
                else -> {
                    when (key.tag as? String) {
                        "letter" -> {
                            val base = key.text.toString().lowercase(Locale.ROOT).firstOrNull()
                            if (base != null) {
                                letterKeys.add(LetterKey(key, base))
                                key.setOnClickListener { onLetterKey(base) }
                            }
                        }
                        "char" -> key.setOnClickListener {
                            onCharacterKey(key.text.toString())
                        }
                    }
                }
            }

            if (key.id == R.id.key_backspace || key.id == R.id.emoji_backspace_button) {
                key.setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            view.isPressed = true
                            startBackspaceRepeat()
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            view.isPressed = false
                            stopBackspaceRepeat()
                            true
                        }
                        else -> false
                    }
                }
            } else {
                key.setOnTouchListener { view, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    false
                }
            }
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
            cell.setOnTouchListener { view, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                false
            }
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

    private fun collectKeyboardRows(view: View) {
        if (view !is ViewGroup) return
        if (view.id != R.id.keyboard_root &&
            view.id != R.id.coding_rows_container &&
            view.childCount > 0
        ) {
            var allButtons = true
            for (index in 0 until view.childCount) {
                if (view.getChildAt(index) !is Button) {
                    allButtons = false
                    break
                }
            }
            if (allButtons) {
                keyboardRows.add(KeyboardRow(view, view.layoutParams.height))
            }
        }
        for (index in 0 until view.childCount) {
            collectKeyboardRows(view.getChildAt(index))
        }
    }

    private fun onCharacterKey(text: String) {
        clearCtrl()
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        clearOneShotShift()
    }

    private fun onLetterKey(base: Char) {
        if (ctrlActive) {
            ctrlActive = false
            updateCtrlState()
            sendCtrlLetter(base)
            return
        }

        val ic = currentInputConnection ?: return
        val text = if (shiftState == ShiftState.OFF) {
            base.lowercaseChar().toString()
        } else {
            base.uppercaseChar().toString()
        }
        ic.commitText(text, 1)

        if (shiftState == ShiftState.ONCE) {
            shiftState = ShiftState.OFF
            updateShiftState()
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

    private fun sendSpecialKey(keyCode: Int) {
        clearCtrl()
        clearOneShotShift()
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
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

    private fun toggleShift() {
        shiftState = when (shiftState) {
            ShiftState.OFF -> ShiftState.ONCE
            ShiftState.ONCE -> ShiftState.LOCK
            ShiftState.LOCK -> ShiftState.OFF
        }
        updateShiftState()
    }

    private fun updateShiftState() {
        if (!::shiftButton.isInitialized) return
        shiftButton.isSelected = shiftState != ShiftState.OFF
        shiftButton.text = if (shiftState == ShiftState.LOCK) "⇪" else "⇧"
        val upper = shiftState != ShiftState.OFF
        for (key in letterKeys) {
            key.view.text = if (upper) {
                key.base.uppercaseChar().toString()
            } else {
                key.base.lowercaseChar().toString()
            }
        }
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
        if (shiftState == ShiftState.ONCE) {
            shiftState = ShiftState.OFF
            updateShiftState()
        }
    }

    private fun applyCodingModePreference() {
        val coding = prefs.getBoolean(DevKeyPrefs.KEY_SHOW_CODING_ROWS, true)
        setCodingMode(coding, save = false)
    }

    private fun toggleCodingRows() {
        setCodingMode(!isCodingMode, save = true)
    }

    private fun setCodingMode(coding: Boolean, save: Boolean) {
        isCodingMode = coding
        if (!isEmojiPanelVisible) {
            codingRowsContainer.visibility = if (coding) View.VISIBLE else View.GONE
            numberRow.visibility = if (coding) View.GONE else View.VISIBLE
        }
        toggleCodingButton.isSelected = coding
        if (save) {
            prefs.edit()
                .putBoolean(DevKeyPrefs.KEY_SHOW_CODING_ROWS, coding)
                .apply()
        }
        keyboardRoot.post { keyboardRoot.requestLayout() }
    }

    private fun openEmojiPanel() {
        if (!::emojiPanel.isInitialized || isEmojiPanelVisible) return
        clearCtrl()
        clearOneShotShift()
        stopBackspaceRepeat()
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
        if (::codingRowsContainer.isInitialized) {
            codingRowsContainer.visibility = if (isCodingMode) View.VISIBLE else View.GONE
        }
        if (::numberRow.isInitialized) {
            numberRow.visibility = if (isCodingMode) View.GONE else View.VISIBLE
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
        private const val EMOJI_PANEL_BASE_HEIGHT_DP = 260f
        private const val EMOJI_CELL_HEIGHT_DP = 44f
        private const val EMOJI_CELL_MARGIN_DP = 2f
        private const val EMOJI_TEXT_SIZE_SP = 24f
        private const val GRAPHEME_LOOKBEHIND_CHARS = 64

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
