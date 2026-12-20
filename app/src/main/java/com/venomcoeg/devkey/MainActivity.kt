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
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var switchCodingRows: SwitchMaterial
    private lateinit var seekBarKeyboardHeight: SeekBar
    private lateinit var textKeyboardHeightValue: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(DevKeyPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        switchCodingRows = findViewById(R.id.switch_coding_rows)
        seekBarKeyboardHeight = findViewById(R.id.seekbar_keyboard_height)
        textKeyboardHeightValue = findViewById(R.id.tv_keyboard_height_value)

        val enableKeyboardButton = findViewById<Button>(R.id.btn_enable_keyboard)
        val selectKeyboardButton = findViewById<Button>(R.id.btn_select_keyboard)
        val hideIconButton = findViewById<Button>(R.id.btn_hide_icon)
        val resetHeightButton = findViewById<Button>(R.id.btn_reset_keyboard_height)

        enableKeyboardButton.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            } catch (ignored: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
                Toast.makeText(
                    this,
                    R.string.enable_keyboard_fallback_hint,
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        selectKeyboardButton.setOnClickListener {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }

        hideIconButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.hide_icon_dialog_title)
                .setMessage(R.string.hide_icon_dialog_message)
                .setNegativeButton(R.string.dialog_cancel, null)
                .setPositiveButton(R.string.dialog_ok) { _, _ ->
                    hideLauncherIcon()
                }
                .show()
        }

        switchCodingRows.isChecked = prefs.getBoolean(
            DevKeyPrefs.KEY_SHOW_CODING_ROWS,
            true
        )
        switchCodingRows.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit()
                .putBoolean(DevKeyPrefs.KEY_SHOW_CODING_ROWS, isChecked)
                .apply()
        }

        setupKeyboardHeightControl(resetHeightButton)
    }

    private fun setupKeyboardHeightControl(resetButton: Button) {
        seekBarKeyboardHeight.max = MAX_HEIGHT_PERCENT - MIN_HEIGHT_PERCENT

        val savedScale = prefs.getFloat(
            DevKeyPrefs.KEY_KEYBOARD_HEIGHT_SCALE,
            DevKeyPrefs.DEFAULT_KEYBOARD_HEIGHT_SCALE
        ).coerceIn(
            DevKeyPrefs.MIN_KEYBOARD_HEIGHT_SCALE,
            DevKeyPrefs.MAX_KEYBOARD_HEIGHT_SCALE
        )
        val initialPercent = (savedScale * 100f).roundToInt()
            .coerceIn(MIN_HEIGHT_PERCENT, MAX_HEIGHT_PERCENT)
        seekBarKeyboardHeight.progress = initialPercent - MIN_HEIGHT_PERCENT
        updateKeyboardHeightLabel(initialPercent)

        seekBarKeyboardHeight.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar?,
                    progress: Int,
                    fromUser: Boolean
                ) {
                    val percent = progress + MIN_HEIGHT_PERCENT
                    updateKeyboardHeightLabel(percent)
                    if (fromUser) {
                        saveKeyboardHeightScale(percent / 100f)
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val percent = (seekBar?.progress ?: 0) + MIN_HEIGHT_PERCENT
                    saveKeyboardHeightScale(percent / 100f)
                }
            }
        )

        resetButton.setOnClickListener {
            seekBarKeyboardHeight.progress = DEFAULT_HEIGHT_PERCENT - MIN_HEIGHT_PERCENT
            updateKeyboardHeightLabel(DEFAULT_HEIGHT_PERCENT)
            saveKeyboardHeightScale(DevKeyPrefs.DEFAULT_KEYBOARD_HEIGHT_SCALE)
        }
    }

    private fun updateKeyboardHeightLabel(percent: Int) {
        textKeyboardHeightValue.text = getString(R.string.keyboard_height_value, percent)
    }

    private fun saveKeyboardHeightScale(scale: Float) {
        prefs.edit()
            .putFloat(DevKeyPrefs.KEY_KEYBOARD_HEIGHT_SCALE, scale)
            .apply()
    }

    override fun onResume() {
        super.onResume()
        if (::switchCodingRows.isInitialized) {
            val show = prefs.getBoolean(DevKeyPrefs.KEY_SHOW_CODING_ROWS, true)
            if (switchCodingRows.isChecked != show) {
                switchCodingRows.isChecked = show
            }
        }
    }

    private fun hideLauncherIcon() {
        val launcherAlias = ComponentName(packageName, LAUNCHER_ALIAS_NAME)
        packageManager.setComponentEnabledSetting(
            launcherAlias,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
        finish()
    }

    companion object {
        private const val LAUNCHER_ALIAS_NAME = "com.venomcoeg.devkey.MainActivityLauncher"
        private const val MIN_HEIGHT_PERCENT = 75
        private const val MAX_HEIGHT_PERCENT = 130
        private const val DEFAULT_HEIGHT_PERCENT = 100
    }
}
