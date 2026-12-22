package com.venomcoeg.devkey

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat

/**
 * Letter key that keeps the main letter centered while drawing a small
 * long-press symbol hint in the top-right corner.
 */
class SymbolHintButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.buttonStyle
) : AppCompatButton(context, attrs, defStyleAttr) {

    var hintText: String = ""
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.devkey_symbol_hint)
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (hintText.isEmpty()) return

        hintPaint.textSize = textSize * HINT_TEXT_SCALE
        val margin = HINT_MARGIN_DP * density
        val baseline = paddingTop + margin - hintPaint.fontMetrics.ascent
        canvas.drawText(
            hintText,
            width - paddingRight - margin,
            baseline,
            hintPaint
        )
    }

    companion object {
        private const val HINT_TEXT_SCALE = 0.52f
        private const val HINT_MARGIN_DP = 4f
    }
}
