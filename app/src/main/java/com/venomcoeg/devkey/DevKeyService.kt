package com.venomcoeg.devkey

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.provider.Settings
import android.util.SparseLongArray
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import java.text.BreakIterator
import java.util.Locale

/**
 * Input policy for the TermKey-style keymap.
 *
 * Plain text commits via InputConnection.commitText for instant response;
 * control keys and Ctrl/Alt combinations dispatch genuine hardware-style
 * KeyEvent pairs so Termux, Vim, tmux and SSH receive real escape sequences.
 */
class DevKeyService : InputMethodService(), DevKeyboardView.Listener {

    private enum class ModState { OFF, LATCHED, LOCKED }

    private data class Mods(val ctrl: Boolean, val alt: Boolean, val shift: Boolean) {
        val meta: Int
            get() {
                var meta = 0
                if (ctrl) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                if (alt) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
                if (shift) meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                return meta
            }
    }

    private val graphemeIterator: BreakIterator = BreakIterator.getCharacterInstance()

    private lateinit var prefs: SharedPreferences
    private lateinit var keyboardView: DevKeyboardView
    private var wordBoundaryPause = true
    private var autoHideDone = false
    private var numericInputMode = false

    private val preferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == DevKeyPrefs.KEY_WORD_BOUNDARY_PAUSE) {
                wordBoundaryPause = prefs.getBoolean(key, true)
            }
            if (::keyboardView.isInitialized) {
                keyboardView.reloadSettings()
            }
        }

    private var shiftState = ModState.OFF
    private var ctrlState = ModState.OFF
    private var altState = ModState.OFF
    private var shiftHeld = false
    private var ctrlHeld = false
    private var altHeld = false
    private var shiftChordUsed = false
    private var ctrlChordUsed = false
    private var altChordUsed = false
    private var lastShiftTap = 0L
    private var lastCtrlTap = 0L
    private var lastAltTap = 0L

    // Monotonic counter: a long press / flick may replace the character just
    // committed on ACTION_DOWN only when no other IME action happened since.
    private var inputGeneration = 0L
    private val commitGenerationByPointer = SparseLongArray()

    override fun onCreate() {
        super.onCreate()
        prefs = applicationContext.getSharedPreferences(DevKeyPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        wordBoundaryPause = prefs.getBoolean(DevKeyPrefs.KEY_WORD_BOUNDARY_PAUSE, true)
        prefs.registerOnSharedPreferenceChangeListener(preferenceChangeListener)
        maybeAutoHideLauncherIcon()
    }

    override fun onCreateInputView(): View {
        val view = DevKeyboardView(this)
        keyboardView = view
        view.bind(this, prefs)
        view.setDialpadMode(numericInputMode)
        publishModifierVisuals()
        return view
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        resetSessionState()
        applyInputTypeMode(attribute)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        resetSessionState()
        applyInputTypeMode(info)
        maybeAutoHideLauncherIcon()
    }

    override fun onFinishInput() {
        resetSessionState()
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        resetSessionState()
        super.onFinishInputView(finishingInput)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        resetSessionState()
    }

    override fun onWindowHidden() {
        resetSessionState()
        super.onWindowHidden()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::keyboardView.isInitialized) keyboardView.reloadSettings()
    }

    override fun onDestroy() {
        resetSessionState()
        if (::prefs.isInitialized) {
            prefs.unregisterOnSharedPreferenceChangeListener(preferenceChangeListener)
        }
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onEvaluateInputViewShown(): Boolean = true

    override fun onCreateCandidatesView(): View? = null

    // ------------------------------------------------------------ lifecycle

    private fun resetSessionState() {
        if (::keyboardView.isInitialized) keyboardView.resetSession()
        shiftState = ModState.OFF
        ctrlState = ModState.OFF
        altState = ModState.OFF
        shiftHeld = false
        ctrlHeld = false
        altHeld = false
        shiftChordUsed = false
        ctrlChordUsed = false
        altChordUsed = false
        lastShiftTap = 0L
        lastCtrlTap = 0L
        lastAltTap = 0L
        commitGenerationByPointer.clear()
        publishModifierVisuals()
    }

    private fun applyInputTypeMode(info: EditorInfo?) {
        val inputType = info?.inputType ?: 0
        val inputClass = inputType and EditorInfo.TYPE_MASK_CLASS
        val variation = inputType and EditorInfo.TYPE_MASK_VARIATION
        // EditorInfo.inputType packs flags in the high bits and the class /
        // variation in masked bitfields. Never compare the raw inputType:
        // banking/e-wallet PIN fields use flags such as NO_SUGGESTIONS,
        // DECIMAL, SIGNED or NUMBER_VARIATION_PASSWORD alongside the class.
        val isNumberOrPhone = inputClass == EditorInfo.TYPE_CLASS_NUMBER ||
            inputClass == EditorInfo.TYPE_CLASS_PHONE
        val passwordInput = inputClass == EditorInfo.TYPE_CLASS_TEXT && (
            variation == EditorInfo.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD
            )
        val numberPassword = isNumberOrPhone &&
            variation == EditorInfo.TYPE_NUMBER_VARIATION_PASSWORD

        // Number/phone class takes priority over every password variation so
        // PIN/OTP/phone fields always get the large numeric dialpad. Text
        // password fields keep normal QWERTY (without candidates/prediction).
        numericInputMode = isNumberOrPhone
        if (passwordInput || numberPassword) {
            // No candidate strip or extracted-text preview on password fields;
            // the keyboard never stores input.
            info?.let {
                it.imeOptions = it.imeOptions or
                    EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                    EditorInfo.IME_FLAG_NO_EXTRACT_UI
            }
            setCandidatesViewShown(false)
            setExtractViewShown(false)
        }
        if (::keyboardView.isInitialized) {
            keyboardView.setDialpadMode(isNumberOrPhone)
        }
    }

    /** Auto-hides the launcher icon once dKey is the selected IME (off the main thread). */
    private fun maybeAutoHideLauncherIcon() {
        if (autoHideDone) return
        if (!prefs.getBoolean(DevKeyPrefs.KEY_AUTO_HIDE_ICON, true)) return
        val selected = Settings.Secure.getString(
            contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD
        ) ?: return
        if (!selected.startsWith("$packageName/")) return
        autoHideDone = true
        val appContext = applicationContext
        Thread {
            try {
                val alias = ComponentName(appContext, LAUNCHER_ALIAS)
                if (appContext.packageManager.getComponentEnabledSetting(alias) !=
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                ) {
                    appContext.packageManager.setComponentEnabledSetting(
                        alias,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            } catch (ignored: Exception) {
            }
        }.start()
    }

    // ------------------------------------------------------------ modifiers

    private fun publishModifierVisuals() {
        if (::keyboardView.isInitialized) {
            keyboardView.setModifierVisuals(
                visualOf(shiftState), visualOf(ctrlState), visualOf(altState)
            )
        }
    }

    private fun visualOf(state: ModState): Int = when (state) {
        ModState.OFF -> 0
        ModState.LATCHED -> 1
        ModState.LOCKED -> 2
    }

    private fun onModifierDown(action: KeyAction) {
        when (action) {
            KeyAction.SHIFT -> {
                shiftHeld = true
                shiftChordUsed = false
            }
            KeyAction.CTRL -> {
                ctrlHeld = true
                ctrlChordUsed = false
            }
            KeyAction.ALT -> {
                altHeld = true
                altChordUsed = false
            }
            else -> Unit
        }
    }

    private fun onModifierUp(action: KeyAction) {
        val now = SystemClock.uptimeMillis()
        when (action) {
            KeyAction.SHIFT -> {
                shiftHeld = false
                val used = shiftChordUsed
                shiftChordUsed = false
                if (!used) {
                    if (shiftState == ModState.LOCKED) {
                        shiftState = ModState.OFF
                        lastShiftTap = 0L
                    } else if (lastShiftTap != 0L && now - lastShiftTap <= DOUBLE_TAP_MS) {
                        shiftState = ModState.LOCKED
                        lastShiftTap = 0L
                    } else {
                        shiftState = ModState.LATCHED
                        lastShiftTap = now
                    }
                }
                publishModifierVisuals()
            }
            KeyAction.CTRL -> {
                ctrlHeld = false
                val used = ctrlChordUsed
                ctrlChordUsed = false
                if (!used) {
                    if (ctrlState == ModState.LOCKED) {
                        ctrlState = ModState.OFF
                        lastCtrlTap = 0L
                    } else if (lastCtrlTap != 0L && now - lastCtrlTap <= DOUBLE_TAP_MS) {
                        ctrlState = ModState.LOCKED
                        lastCtrlTap = 0L
                    } else {
                        ctrlState = ModState.LATCHED
                        lastCtrlTap = now
                    }
                }
                publishModifierVisuals()
            }
            KeyAction.ALT -> {
                altHeld = false
                val used = altChordUsed
                altChordUsed = false
                if (!used) {
                    if (altState == ModState.LOCKED) {
                        altState = ModState.OFF
                        lastAltTap = 0L
                    } else if (lastAltTap != 0L && now - lastAltTap <= DOUBLE_TAP_MS) {
                        altState = ModState.LOCKED
                        lastAltTap = 0L
                    } else {
                        altState = ModState.LATCHED
                        lastAltTap = now
                    }
                }
                publishModifierVisuals()
            }
            else -> Unit
        }
    }

    private fun onModifierCancel(action: KeyAction) {
        when (action) {
            KeyAction.SHIFT -> {
                shiftHeld = false
                shiftChordUsed = false
            }
            KeyAction.CTRL -> {
                ctrlHeld = false
                ctrlChordUsed = false
            }
            KeyAction.ALT -> {
                altHeld = false
                altChordUsed = false
            }
            else -> Unit
        }
        publishModifierVisuals()
    }

    private fun consumeModifiersFor(key: KeySpec): Mods {
        val ctrl = ctrlHeld || ctrlState != ModState.OFF
        val alt = altHeld || altState != ModState.OFF
        val shift = shiftHeld || shiftState != ModState.OFF
        if (ctrlState == ModState.LATCHED) ctrlState = ModState.OFF
        if (altState == ModState.LATCHED) altState = ModState.OFF
        if (shiftState == ModState.LATCHED) shiftState = ModState.OFF
        if (ctrlHeld) ctrlChordUsed = true
        if (altHeld) altChordUsed = true
        if (shiftHeld) shiftChordUsed = true
        lastShiftTap = 0L
        lastCtrlTap = 0L
        lastAltTap = 0L
        publishModifierVisuals()
        return Mods(ctrl, alt, shift)
    }

    private fun lockedMods() = Mods(
        ctrlState != ModState.OFF,
        altState != ModState.OFF,
        shiftState != ModState.OFF
    )

    // ---------------------------------------------------------- key events

    override fun onKeyDown(key: KeySpec, pointerId: Int) {
        when (key.action) {
            KeyAction.SHIFT, KeyAction.CTRL, KeyAction.ALT -> {
                onModifierDown(key.action)
                return
            }
            KeyAction.SPACE -> return // commits on release for cursor slide
            KeyAction.GEAR, KeyAction.EDIT_MACROS -> return
            KeyAction.LAYER_123, KeyAction.LAYER_CODE, KeyAction.LAYER_NAV,
            KeyAction.LAYER_FN, KeyAction.LAYER_ABC, KeyAction.LAYER_MACROS,
            KeyAction.OPEN_CODE -> return
            else -> Unit
        }
        commitGenerationByPointer.delete(pointerId)
        val mods = consumeModifiersFor(key)
        when (key.action) {
            KeyAction.CHAR -> handleChar(key, mods, pointerId)
            KeyAction.PAIR -> handlePair(key, mods, pointerId)
            KeyAction.BACKSPACE -> handleBackspace(mods)
            KeyAction.DEL_FORWARD -> handleDeleteForward(mods)
            KeyAction.ENTER -> sendKeyEventWithMeta(KeyEvent.KEYCODE_ENTER, mods)
            KeyAction.TAB -> sendKeyEventWithMeta(KeyEvent.KEYCODE_TAB, mods)
            KeyAction.ESC -> sendKeyEventWithMeta(KeyEvent.KEYCODE_ESCAPE, mods)
            KeyAction.ARROW_LEFT -> sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_LEFT, mods)
            KeyAction.ARROW_UP -> sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_UP, mods)
            KeyAction.ARROW_DOWN -> sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_DOWN, mods)
            KeyAction.ARROW_RIGHT -> sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_RIGHT, mods)
            KeyAction.GLOBE -> switchIme()
            KeyAction.FN_FUNCTION -> sendFunctionKey(key.arg, mods)
            KeyAction.NAV_HOME -> sendKeyEventWithMeta(KeyEvent.KEYCODE_MOVE_HOME, mods)
            KeyAction.NAV_END -> sendKeyEventWithMeta(KeyEvent.KEYCODE_MOVE_END, mods)
            KeyAction.NAV_PGUP -> sendKeyEventWithMeta(KeyEvent.KEYCODE_PAGE_UP, mods)
            KeyAction.NAV_PGDN -> sendKeyEventWithMeta(KeyEvent.KEYCODE_PAGE_DOWN, mods)
            KeyAction.NAV_WORD_LEFT ->
                sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_LEFT, mods.copy(ctrl = true))
            KeyAction.NAV_WORD_RIGHT ->
                sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_RIGHT, mods.copy(ctrl = true))
            KeyAction.NAV_STOP -> sendCtrlKey(KeyEvent.KEYCODE_C, mods)
            KeyAction.NAV_HISTORY -> sendCtrlKey(KeyEvent.KEYCODE_R, mods)
            KeyAction.NAV_CLEAR -> sendCtrlKey(KeyEvent.KEYCODE_L, mods)
            KeyAction.NAV_CUT_WORD -> sendCtrlKey(KeyEvent.KEYCODE_W, mods)
            KeyAction.NAV_CUT_LEFT -> sendCtrlKey(KeyEvent.KEYCODE_U, mods)
            KeyAction.NAV_CUT -> performCut(mods)
            KeyAction.NAV_COPY -> performCopy(mods)
            KeyAction.NAV_PASTE -> performPaste(mods)
            KeyAction.NAV_DEL -> sendKeyEventWithMeta(KeyEvent.KEYCODE_FORWARD_DEL, mods)
            KeyAction.NAV_INSERT -> sendKeyEventWithMeta(KeyEvent.KEYCODE_INSERT, mods)
            KeyAction.SNIPPET_TEXT -> commitSnippet(key.arg)
            KeyAction.SNIPPET_RUN -> {
                commitSnippet(key.arg)
                sendKeyEventWithMeta(KeyEvent.KEYCODE_ENTER, Mods(false, false, false))
            }
            KeyAction.SNIPPET_KEYS -> executeKeysMacro(key.arg)
            else -> Unit
        }
    }

    override fun onKeyUp(key: KeySpec, pointerId: Int) {
        commitGenerationByPointer.delete(pointerId)
        when (key.action) {
            KeyAction.SHIFT, KeyAction.CTRL, KeyAction.ALT -> onModifierUp(key.action)
            KeyAction.SPACE -> handleSpaceUp(key)
            KeyAction.GEAR, KeyAction.EDIT_MACROS -> openSettings()
            else -> Unit
        }
    }

    override fun onKeyCancel(key: KeySpec, pointerId: Int) {
        commitGenerationByPointer.delete(pointerId)
        when (key.action) {
            KeyAction.SHIFT, KeyAction.CTRL, KeyAction.ALT -> onModifierCancel(key.action)
            else -> Unit
        }
    }

    override fun onKeyLongPress(key: KeySpec, pointerId: Int): Boolean {
        val generation = commitGenerationByPointer.get(pointerId, -1L)
        commitGenerationByPointer.delete(pointerId)
        return when {
            key.action == KeyAction.PAIR -> {
                replaceLastCommitWithPair(key, generation)
                true
            }
            key.hintIsLegend && key.hint.isNotEmpty() -> {
                replaceLastCommitWithText(key.hint, generation)
                true
            }
            else -> false
        }
    }

    override fun onKeyFlick(key: KeySpec, pointerId: Int): Boolean = onKeyLongPress(key, pointerId)

    override fun onKeyRepeat(key: KeySpec, pointerId: Int): Long {
        val mods = lockedMods()
        when (key.action) {
            KeyAction.BACKSPACE -> {
                handleBackspace(mods)
                return boundaryPause()
            }
            KeyAction.DEL_FORWARD -> {
                handleDeleteForward(mods)
                return boundaryPauseForward()
            }
            KeyAction.ARROW_LEFT -> {
                sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_LEFT, mods)
                return boundaryPause()
            }
            KeyAction.ARROW_RIGHT -> {
                sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_RIGHT, mods)
                return boundaryPause()
            }
            KeyAction.ARROW_UP -> sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_UP, mods)
            KeyAction.ARROW_DOWN -> sendKeyEventWithMeta(KeyEvent.KEYCODE_DPAD_DOWN, mods)
            else -> Unit
        }
        return 0L
    }

    override fun onKeySwipe(key: KeySpec, direction: Int, pointerId: Int): Boolean {
        when (key.action) {
            KeyAction.BACKSPACE -> if (direction == SWIPE_LEFT) {
                deleteWordBackward()
                return true
            }
            KeyAction.ENTER -> if (direction == SWIPE_LEFT) {
                sendKeyEventWithMeta(KeyEvent.KEYCODE_ESCAPE, Mods(false, false, false))
                return true
            }
            KeyAction.SHIFT -> if (direction == SWIPE_RIGHT) {
                sendCtrlKey(KeyEvent.KEYCODE_C, Mods(false, false, false))
                return true
            }
            KeyAction.SPACE -> if (direction == SWIPE_UP) {
                performPaste(Mods(false, false, false))
                return true
            }
            else -> Unit
        }
        return false
    }

    override fun onSpaceSlide(key: KeySpec, direction: Int, pointerId: Int) {
        val keyCode = if (direction > 0) {
            KeyEvent.KEYCODE_DPAD_RIGHT
        } else {
            KeyEvent.KEYCODE_DPAD_LEFT
        }
        sendKeyEventWithMeta(keyCode, Mods(false, false, false))
    }

    override fun onLayerChanged(layer: Layer) {
        // Layer switches are handled entirely by the view; modifiers stay as-is
        // so a latched Ctrl/Shift keeps working across layers.
    }

    // ------------------------------------------------------------- text

    private fun handleChar(key: KeySpec, mods: Mods, pointerId: Int) {
        val text = if (key.uppercase && mods.shift) key.upperText else key.text
        if (text.length == 1 && (mods.ctrl || mods.alt)) {
            val keyCode = keyCodeForChar(text[0])
            if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                sendKeyEventWithMeta(keyCode, mods)
                return
            }
        }
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        inputGeneration++
        if (key.hintIsLegend && key.hint.isNotEmpty()) {
            commitGenerationByPointer.put(pointerId, inputGeneration)
        }
    }

    private fun handlePair(key: KeySpec, mods: Mods, pointerId: Int) {
        if (mods.ctrl || mods.alt) {
            val keyCode = keyCodeForChar(key.text[0])
            if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                sendKeyEventWithMeta(keyCode, mods)
                return
            }
        }
        val ic = currentInputConnection ?: return
        ic.commitText(key.text, 1)
        inputGeneration++
        commitGenerationByPointer.put(pointerId, inputGeneration)
    }

    private fun replaceLastCommitWithText(replacement: String, commitGeneration: Long) {
        val ic = currentInputConnection ?: return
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

    private fun replaceLastCommitWithPair(key: KeySpec, commitGeneration: Long) {
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        try {
            if (commitGeneration >= 0L && commitGeneration == inputGeneration) {
                ic.deleteSurroundingText(1, 0)
            }
            ic.commitText(key.text + key.arg, 1)
            val now = SystemClock.uptimeMillis()
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, 0))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT, 0))
        } finally {
            ic.endBatchEdit()
        }
        inputGeneration++
    }

    private fun commitSnippet(text: String) {
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        inputGeneration++
    }

    private fun executeKeysMacro(notation: String) {
        val textBuffer = StringBuilder()
        var index = 0
        while (index < notation.length) {
            val char = notation[index]
            if (char == '<') {
                val close = notation.indexOf('>', index + 1)
                if (close > index + 1) {
                    if (textBuffer.isNotEmpty()) {
                        commitSnippet(textBuffer.toString())
                        textBuffer.setLength(0)
                    }
                    executeMacroToken(notation.substring(index + 1, close))
                    index = close + 1
                    continue
                }
            }
            textBuffer.append(char)
            index++
        }
        if (textBuffer.isNotEmpty()) {
            commitSnippet(textBuffer.toString())
        }
    }

    private fun executeMacroToken(token: String) {
        var ctrl = false
        var alt = false
        var shift = false
        var name = token
        var changed = true
        while (changed && name.isNotEmpty() && name.contains('-')) {
            changed = false
            when (name.substringBefore('-').lowercase(Locale.ROOT)) {
                "c" -> {
                    ctrl = true
                    name = name.substringAfter('-')
                    changed = true
                }
                "a", "m" -> {
                    alt = true
                    name = name.substringAfter('-')
                    changed = true
                }
                "s" -> {
                    shift = true
                    name = name.substringAfter('-')
                    changed = true
                }
            }
        }
        val mods = Mods(ctrl, alt, shift)
        val lower = name.lowercase(Locale.ROOT)
        val fnIndex = if (lower.startsWith("f")) lower.substring(1).toIntOrNull() else null
        val keyCode = when {
            fnIndex != null && fnIndex in 1..12 -> KeyEvent.KEYCODE_F1 + fnIndex - 1
            else -> when (lower) {
                "esc" -> KeyEvent.KEYCODE_ESCAPE
                "tab" -> KeyEvent.KEYCODE_TAB
                "cr", "enter", "return" -> KeyEvent.KEYCODE_ENTER
                "bs", "backspace" -> KeyEvent.KEYCODE_DEL
                "del", "delete" -> KeyEvent.KEYCODE_FORWARD_DEL
                "ins", "insert" -> KeyEvent.KEYCODE_INSERT
                "space" -> KeyEvent.KEYCODE_SPACE
                "up" -> KeyEvent.KEYCODE_DPAD_UP
                "down" -> KeyEvent.KEYCODE_DPAD_DOWN
                "left" -> KeyEvent.KEYCODE_DPAD_LEFT
                "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
                "home" -> KeyEvent.KEYCODE_MOVE_HOME
                "end" -> KeyEvent.KEYCODE_MOVE_END
                "pgup", "pageup" -> KeyEvent.KEYCODE_PAGE_UP
                "pgdn", "pagedown" -> KeyEvent.KEYCODE_PAGE_DOWN
                "lt" -> {
                    commitSnippet("<")
                    return
                }
                else -> {
                    val single = name.firstOrNull() ?: return
                    if (name.length == 1) keyCodeForChar(single) else KeyEvent.KEYCODE_UNKNOWN
                }
            }
        }
        if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
            sendKeyEventWithMeta(keyCode, mods)
        }
    }

    // ------------------------------------------------------------- editing

    private fun handleBackspace(mods: Mods) {
        if (mods.ctrl || mods.alt) {
            sendKeyEventWithMeta(KeyEvent.KEYCODE_DEL, mods)
            return
        }
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            inputGeneration++
            return
        }
        val before = ic.getTextBeforeCursor(GRAPHEME_LOOKBEHIND, 0)?.toString()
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

    private fun handleDeleteForward(mods: Mods) {
        sendKeyEventWithMeta(KeyEvent.KEYCODE_FORWARD_DEL, mods)
    }

    private fun deleteWordBackward() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            inputGeneration++
            return
        }
        val before = ic.getTextBeforeCursor(128, 0)?.toString()
        if (before.isNullOrEmpty()) {
            ic.deleteSurroundingText(1, 0)
            inputGeneration++
            return
        }
        var end = before.length
        while (end > 0 && before[end - 1].isWhitespace()) end--
        if (end == 0) {
            ic.deleteSurroundingText(1, 0)
            inputGeneration++
            return
        }
        if (isWordChar(before[end - 1])) {
            while (end > 0 && isWordChar(before[end - 1])) end--
        } else {
            while (end > 0 && !before[end - 1].isWhitespace() && !isWordChar(before[end - 1])) end--
        }
        val deleteCount = before.length - end
        if (deleteCount > 0) {
            ic.deleteSurroundingText(deleteCount, 0)
        }
        inputGeneration++
    }

    private fun boundaryPause(): Long {
        if (!wordBoundaryPause) return 0L
        val ic = currentInputConnection ?: return 0L
        val before = ic.getTextBeforeCursor(2, 0)?.toString() ?: return 0L
        if (before.length < 2) return 0L
        // Next char to delete (right) vs the char left of it: a class change
        // (word <-> separator) means the following tick crosses a word or
        // path-segment boundary, so hold it back for a tactile detent. A
        // single space is not a second boundary, so "foo bar" pauses once.
        val next = before[before.length - 1]
        val left = before[before.length - 2]
        return if (isWordChar(next) != isWordChar(left) && left != ' ') {
            BOUNDARY_PAUSE_MS
        } else {
            0L
        }
    }

    private fun boundaryPauseForward(): Long {
        if (!wordBoundaryPause) return 0L
        val ic = currentInputConnection ?: return 0L
        val before = ic.getTextBeforeCursor(1, 0)?.toString() ?: return 0L
        val after = ic.getTextAfterCursor(1, 0)?.toString() ?: return 0L
        if (before.isEmpty() || after.isEmpty()) return 0L
        // Char just deleted (left of cursor) vs the next one to delete: pause
        // once per boundary; suppressing when the next char is a space keeps
        // single-space gaps from detenting twice.
        return if (isWordChar(before[0]) != isWordChar(after[0]) && after[0] != ' ') {
            BOUNDARY_PAUSE_MS
        } else {
            0L
        }
    }

    private fun isWordChar(char: Char): Boolean = char.isLetterOrDigit() || char == '_'

    private fun handleSpaceUp(key: KeySpec) {
        val mods = consumeModifiersFor(key)
        if (mods.ctrl || mods.alt) {
            sendKeyEventWithMeta(KeyEvent.KEYCODE_SPACE, mods)
            return
        }
        val ic = currentInputConnection ?: return
        ic.commitText(" ", 1)
        inputGeneration++
    }

    // ----------------------------------------------------------- shortcuts

    private fun performCopy(mods: Mods) {
        val ic = currentInputConnection
        val selected = ic?.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            try {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("dKey", selected))
            } catch (ignored: Exception) {
            }
        } else {
            sendCtrlKey(KeyEvent.KEYCODE_C, mods)
        }
    }

    private fun performCut(mods: Mods) {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            try {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("dKey", selected))
            } catch (ignored: Exception) {
            }
            ic.commitText("", 1)
            inputGeneration++
        } else {
            sendCtrlKey(KeyEvent.KEYCODE_X, mods)
        }
    }

    private fun performPaste(mods: Mods) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        val ic = currentInputConnection
        val text = clipboard?.primaryClip?.let { clip ->
            if (clip.itemCount > 0) clip.getItemAt(0)?.coerceToText(this)?.toString() else null
        }
        if (!text.isNullOrEmpty() && ic != null) {
            ic.commitText(text, 1)
            inputGeneration++
        } else {
            sendCtrlKey(KeyEvent.KEYCODE_V, mods)
        }
    }

    private fun sendKeyEventWithMeta(keyCode: Int, mods: Mods) {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        val meta = mods.meta
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta))
        inputGeneration++
    }

    private fun sendCtrlKey(keyCode: Int, mods: Mods) {
        sendKeyEventWithMeta(keyCode, Mods(true, mods.alt, mods.shift))
    }

    private fun sendFunctionKey(index: String, mods: Mods) {
        val number = index.toIntOrNull() ?: return
        sendKeyEventWithMeta(KeyEvent.KEYCODE_F1 + number - 1, mods)
    }

    private fun keyCodeForChar(char: Char): Int = when (char) {
        in 'a'..'z' -> KeyEvent.KEYCODE_A + (char - 'a')
        in 'A'..'Z' -> KeyEvent.KEYCODE_A + (char - 'A')
        in '0'..'9' -> KeyEvent.KEYCODE_0 + (char - '0')
        ' ' -> KeyEvent.KEYCODE_SPACE
        '[' -> KeyEvent.KEYCODE_LEFT_BRACKET
        ']' -> KeyEvent.KEYCODE_RIGHT_BRACKET
        '\\' -> KeyEvent.KEYCODE_BACKSLASH
        ';' -> KeyEvent.KEYCODE_SEMICOLON
        '\'' -> KeyEvent.KEYCODE_APOSTROPHE
        ',' -> KeyEvent.KEYCODE_COMMA
        '.' -> KeyEvent.KEYCODE_PERIOD
        '/' -> KeyEvent.KEYCODE_SLASH
        '-' -> KeyEvent.KEYCODE_MINUS
        '=' -> KeyEvent.KEYCODE_EQUALS
        '`' -> KeyEvent.KEYCODE_GRAVE
        else -> KeyEvent.KEYCODE_UNKNOWN
    }

    private fun switchIme() {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            // switchInputMethod(String) is a hidden API; the public contract is
            // the system picker, which lists every enabled IME (including dKey).
            imm.showInputMethodPicker()
        } catch (ignored: Exception) {
        }
    }

    private fun openSettings() {
        try {
            val intent = Intent(this, MainActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (ignored: Exception) {
        }
    }

    companion object {
        private const val DOUBLE_TAP_MS = 300L
        private const val GRAPHEME_LOOKBEHIND = 64
        private const val BOUNDARY_PAUSE_MS = 140L
        private const val LAUNCHER_ALIAS = "com.venomcoeg.devkey.MainActivityLauncher"
        private const val SWIPE_LEFT = -1
        private const val SWIPE_RIGHT = 1
        private const val SWIPE_UP = 2
    }
}
