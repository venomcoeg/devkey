package com.venomcoeg.devkey

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(DevKeyPrefs.PREFS_NAME, Context.MODE_PRIVATE)

        setupSetupButtons()
        setupThemeControls()
        setupAccentControls()
        setupSwitches()
        setupSizeControls()
    }

    override fun onResume() {
        super.onResume()
        refreshIconButtons()
    }

    private fun setupSetupButtons() {
        findViewById<Button>(R.id.btn_enable_keyboard).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            } catch (ignored: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
                Toast.makeText(this, R.string.enable_keyboard_fallback_hint, Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btn_select_keyboard).setOnClickListener {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }

        findViewById<Button>(R.id.btn_hide_icon).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.hide_icon_dialog_title)
                .setMessage(R.string.hide_icon_dialog_message)
                .setNegativeButton(R.string.dialog_cancel, null)
                .setPositiveButton(R.string.dialog_ok) { _, _ -> setLauncherIconVisible(false) }
                .show()
        }

        findViewById<Button>(R.id.btn_show_icon).setOnClickListener {
            setLauncherIconVisible(true)
            Toast.makeText(this, R.string.toast_icon_shown, Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupThemeControls() {
        val group = findViewById<RadioGroup>(R.id.group_theme)
        val saved = prefs.getString(DevKeyPrefs.KEY_THEME_MODE, DevKeyPrefs.DEFAULT_THEME_MODE)
        when (saved) {
            DevKeyPrefs.THEME_LIGHT -> group.check(R.id.radio_theme_light)
            DevKeyPrefs.THEME_DARK -> group.check(R.id.radio_theme_dark)
            else -> group.check(R.id.radio_theme_system)
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.radio_theme_light -> DevKeyPrefs.THEME_LIGHT
                R.id.radio_theme_dark -> DevKeyPrefs.THEME_DARK
                else -> DevKeyPrefs.THEME_SYSTEM
            }
            prefs.edit().putString(DevKeyPrefs.KEY_THEME_MODE, mode).apply()
        }
    }

    private fun setupAccentControls() {
        val group = findViewById<RadioGroup>(R.id.group_accent)
        val saved = prefs.getString(DevKeyPrefs.KEY_ACCENT, DevKeyPrefs.DEFAULT_ACCENT)
        when (saved) {
            DevKeyPrefs.ACCENT_HACKER -> group.check(R.id.radio_accent_hacker)
            DevKeyPrefs.ACCENT_CYAN -> group.check(R.id.radio_accent_cyan)
            DevKeyPrefs.ACCENT_PURPLE -> group.check(R.id.radio_accent_purple)
            DevKeyPrefs.ACCENT_AMBER -> group.check(R.id.radio_accent_amber)
            DevKeyPrefs.ACCENT_RED -> group.check(R.id.radio_accent_red)
            else -> group.check(R.id.radio_accent_mint)
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            val accent = when (checkedId) {
                R.id.radio_accent_hacker -> DevKeyPrefs.ACCENT_HACKER
                R.id.radio_accent_cyan -> DevKeyPrefs.ACCENT_CYAN
                R.id.radio_accent_purple -> DevKeyPrefs.ACCENT_PURPLE
                R.id.radio_accent_amber -> DevKeyPrefs.ACCENT_AMBER
                R.id.radio_accent_red -> DevKeyPrefs.ACCENT_RED
                else -> DevKeyPrefs.ACCENT_MINT
            }
            prefs.edit().putString(DevKeyPrefs.KEY_ACCENT, accent).apply()
        }
    }

    private fun setupSwitches() {
        bindSwitch(R.id.switch_key_borders, DevKeyPrefs.KEY_BORDERS, false)
        bindSwitch(R.id.switch_key_popup, DevKeyPrefs.KEY_POPUP, true)
        bindSwitch(R.id.switch_haptics, DevKeyPrefs.KEY_HAPTICS, true)
        bindSwitch(R.id.switch_swipes, DevKeyPrefs.KEY_SWIPES, true)
        bindSwitch(R.id.switch_space_cursor, DevKeyPrefs.KEY_SPACE_CURSOR, true)
        bindSwitch(R.id.switch_word_pause, DevKeyPrefs.KEY_WORD_BOUNDARY_PAUSE, true)
        bindSwitch(R.id.switch_auto_hide, DevKeyPrefs.KEY_AUTO_HIDE_ICON, true)
    }

    private fun bindSwitch(viewId: Int, prefKey: String, defaultValue: Boolean) {
        val switch = findViewById<SwitchMaterial>(viewId)
        switch.isChecked = prefs.getBoolean(prefKey, defaultValue)
        switch.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(prefKey, isChecked).apply()
        }
    }

    private fun setupSizeControls() {
        val heightSeek = findViewById<SeekBar>(R.id.seekbar_key_height)
        val heightValue = findViewById<TextView>(R.id.tv_key_height_value)
        heightSeek.max = DevKeyPrefs.MAX_KEY_HEIGHT_DP - DevKeyPrefs.MIN_KEY_HEIGHT_DP
        val savedHeight = prefs.getInt(
            DevKeyPrefs.KEY_HEIGHT_DP, DevKeyPrefs.DEFAULT_KEY_HEIGHT_DP
        ).coerceIn(DevKeyPrefs.MIN_KEY_HEIGHT_DP, DevKeyPrefs.MAX_KEY_HEIGHT_DP)
        heightSeek.progress = savedHeight - DevKeyPrefs.MIN_KEY_HEIGHT_DP
        updateHeightLabel(heightValue, savedHeight)
        heightSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val height = progress + DevKeyPrefs.MIN_KEY_HEIGHT_DP
                updateHeightLabel(heightValue, height)
                if (fromUser) {
                    prefs.edit().putInt(DevKeyPrefs.KEY_HEIGHT_DP, height).apply()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val height = (seekBar?.progress ?: 0) + DevKeyPrefs.MIN_KEY_HEIGHT_DP
                prefs.edit().putInt(DevKeyPrefs.KEY_HEIGHT_DP, height).apply()
            }
        })

        val delaySeek = findViewById<SeekBar>(R.id.seekbar_long_press)
        val delayValue = findViewById<TextView>(R.id.tv_long_press_value)
        delaySeek.max = (DevKeyPrefs.MAX_LONG_PRESS_DELAY - DevKeyPrefs.MIN_LONG_PRESS_DELAY) /
            DevKeyPrefs.LONG_PRESS_DELAY_STEP
        val savedDelay = prefs.getInt(
            DevKeyPrefs.KEY_LONG_PRESS_DELAY, DevKeyPrefs.DEFAULT_LONG_PRESS_DELAY
        ).coerceIn(DevKeyPrefs.MIN_LONG_PRESS_DELAY, DevKeyPrefs.MAX_LONG_PRESS_DELAY)
        delaySeek.progress = (savedDelay - DevKeyPrefs.MIN_LONG_PRESS_DELAY) /
            DevKeyPrefs.LONG_PRESS_DELAY_STEP
        updateDelayLabel(delayValue, savedDelay)
        delaySeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val delay = progress * DevKeyPrefs.LONG_PRESS_DELAY_STEP +
                    DevKeyPrefs.MIN_LONG_PRESS_DELAY
                updateDelayLabel(delayValue, delay)
                if (fromUser) {
                    prefs.edit().putInt(DevKeyPrefs.KEY_LONG_PRESS_DELAY, delay).apply()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val delay = (seekBar?.progress ?: 0) * DevKeyPrefs.LONG_PRESS_DELAY_STEP +
                    DevKeyPrefs.MIN_LONG_PRESS_DELAY
                prefs.edit().putInt(DevKeyPrefs.KEY_LONG_PRESS_DELAY, delay).apply()
            }
        })

        findViewById<Button>(R.id.btn_reset_size).setOnClickListener {
            heightSeek.progress = DevKeyPrefs.DEFAULT_KEY_HEIGHT_DP - DevKeyPrefs.MIN_KEY_HEIGHT_DP
            delaySeek.progress = (DevKeyPrefs.DEFAULT_LONG_PRESS_DELAY - DevKeyPrefs.MIN_LONG_PRESS_DELAY) /
                DevKeyPrefs.LONG_PRESS_DELAY_STEP
            prefs.edit()
                .putInt(DevKeyPrefs.KEY_HEIGHT_DP, DevKeyPrefs.DEFAULT_KEY_HEIGHT_DP)
                .putInt(DevKeyPrefs.KEY_LONG_PRESS_DELAY, DevKeyPrefs.DEFAULT_LONG_PRESS_DELAY)
                .apply()
            updateHeightLabel(heightValue, DevKeyPrefs.DEFAULT_KEY_HEIGHT_DP)
            updateDelayLabel(delayValue, DevKeyPrefs.DEFAULT_LONG_PRESS_DELAY)
        }
    }

    private fun updateHeightLabel(view: TextView, heightDp: Int) {
        view.text = getString(R.string.setting_key_height_value, heightDp)
    }

    private fun updateDelayLabel(view: TextView, delayMs: Int) {
        view.text = getString(R.string.setting_long_press_value, delayMs)
    }

    private fun refreshIconButtons() {
        val alias = ComponentName(packageName, LAUNCHER_ALIAS_NAME)
        val state = packageManager.getComponentEnabledSetting(alias)
        val hidden = state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        findViewById<Button>(R.id.btn_hide_icon).isEnabled = !hidden
        findViewById<Button>(R.id.btn_show_icon).isEnabled = hidden
    }

    private fun setLauncherIconVisible(visible: Boolean) {
        val alias = ComponentName(packageName, LAUNCHER_ALIAS_NAME)
        val state = if (visible) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        packageManager.setComponentEnabledSetting(alias, state, PackageManager.DONT_KILL_APP)
        refreshIconButtons()
    }

    companion object {
        private const val LAUNCHER_ALIAS_NAME = "com.venomcoeg.devkey.MainActivityLauncher"
    }
}
