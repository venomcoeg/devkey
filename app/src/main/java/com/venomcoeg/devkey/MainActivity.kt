package com.venomcoeg.devkey

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var switchCodingRows: SwitchMaterial

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(DevKeyPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        switchCodingRows = findViewById(R.id.switch_coding_rows)

        val enableKeyboardButton = findViewById<Button>(R.id.btn_enable_keyboard)
        val selectKeyboardButton = findViewById<Button>(R.id.btn_select_keyboard)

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

        switchCodingRows.isChecked = prefs.getBoolean(
            DevKeyPrefs.KEY_SHOW_CODING_ROWS,
            true
        )
        switchCodingRows.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit()
                .putBoolean(DevKeyPrefs.KEY_SHOW_CODING_ROWS, isChecked)
                .apply()
        }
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
}
