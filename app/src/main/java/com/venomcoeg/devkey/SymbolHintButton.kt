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
    private val hintMarginPx = HINT_MARGIN_DP * density
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.devkey_symbol_hint)
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private var cachedTextSize = -1f
    private var cachedAscent = 0f
    private var cachedHintX = 0f
    private var cachedWidth = -1

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val hint = hintText
        if (hint.isEmpty()) return

        val currentTextSize = textSize
        if (currentTextSize != cachedTextSize) {
            cachedTextSize = currentTextSize
            hintPaint.textSize = currentTextSize * HINT_TEXT_SCALE
            cachedAscent = hintPaint.ascent()
        }
        if (width != cachedWidth) {
            cachedWidth = width
            cachedHintX = width - paddingRight - hintMarginPx
        }
        val baseline = paddingTop + hintMarginPx - cachedAscent
        canvas.drawText(hint, cachedHintX, baseline, hintPaint)
    }

    companion object {
        private const val HINT_TEXT_SCALE = 0.52f
        private const val HINT_MARGIN_DP = 4f
    }
}
