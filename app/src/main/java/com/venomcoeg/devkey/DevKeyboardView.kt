package com.venomcoeg.devkey

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.SparseArray
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Fully custom-drawn TermKey-style keyboard.
 *
 * One View renders the whole six-row keymap into a single offscreen bitmap
 * (cached per layer/theme/modifier state) so every key press is one GPU blit
 * plus a single pressed-key redraw. Pointer states are pooled so typing never
 * allocates objects per tap, and all key rects are precomputed so touch
 * hit-testing never walks a view tree.
 */
class DevKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onKeyDown(key: KeySpec, pointerId: Int)
        fun onKeyUp(key: KeySpec, pointerId: Int)
        fun onKeyCancel(key: KeySpec, pointerId: Int)
        fun onKeyLongPress(key: KeySpec, pointerId: Int): Boolean
        fun onKeyFlick(key: KeySpec, pointerId: Int): Boolean
        /** Returns extra ms to pause before the next repeat tick (0 = none). */
        fun onKeyRepeat(key: KeySpec, pointerId: Int): Long
        fun onKeySwipe(key: KeySpec, direction: Int, pointerId: Int): Boolean
        fun onSpaceSlide(key: KeySpec, direction: Int, pointerId: Int)
        fun onLayerChanged(layer: Layer)
    }

    private inner class PointerState {
        var pointerId = -1
        var key: KeySpec? = null
        var keyIndex = -1
        var layerAtDown: Layer = Layer.SHELL
        var left = 0f
        var top = 0f
        var right = 0f
        var bottom = 0f
        var downX = 0f
        var downY = 0f
        var active = false
        var longPressFired = false
        var flickFired = false
        var slid = false
        var slideAnchorX = 0f
        var oneshot = false
        var oneshotHoverIndex = -1
        var oneshotMovedOut = false
        var sourceLeft = 0f
        var sourceTop = 0f
        var sourceRight = 0f
        var sourceBottom = 0f
        var longPressRunnable: Runnable? = null
        var repeatRunnable: RepeatRunnable? = null

        fun reset() {
            key = null
            keyIndex = -1
            active = true
            longPressFired = false
            flickFired = false
            slid = false
            oneshot = false
            oneshotHoverIndex = -1
            oneshotMovedOut = false
        }
    }

    private inner class RepeatRunnable(private val state: PointerState) : Runnable {
        override fun run() {
            val pointerId = state.pointerId
            if (pointerStates.get(pointerId) !== state) return
            val key = state.key ?: return
            val pause = listener?.onKeyRepeat(key, pointerId) ?: 0L
            if (pointerStates.get(pointerId) === state) {
                uiHandler.postDelayed(this, REPEAT_INTERVAL_MS + pause.coerceAtLeast(0L))
            }
        }
    }

    private var listener: Listener? = null
    private var prefs: SharedPreferences? = null
    private var palette: KeyboardPalette = KeyboardTheme.defaultPalette()
    private val density = resources.displayMetrics.density

    private var layer: Layer = Layer.SHELL
    private var dialpadMode = false
    private var flatKeys: List<KeySpec> = KeyboardLayouts.shell.keys
    private var bounds = FloatArray(flatKeys.size * 4)
    private var geometryDirty = true
    private var cacheDirty = true
    private var cacheBitmap: Bitmap? = null
    private var cacheCanvas: Canvas? = null
    private var bgBitmap: Bitmap? = null
    private var bgDirty = true

    private var keyHeightDp = DevKeyPrefs.DEFAULT_KEY_HEIGHT_DP
    private var keyHeightPx = dp(DevKeyPrefs.DEFAULT_KEY_HEIGHT_DP.toFloat())
    private var gapPx = dp(GAP_DP)
    private var paddingPx = dp(PADDING_DP)
    private var radiusPx = dp(KEY_RADIUS_DP)
    private var keyPopup = true
    private var bordersEnabled = false
    private var hapticsEnabled = true
    private var swipesEnabled = true
    private var spaceCursorEnabled = true
    private var longPressDelayMs = DevKeyPrefs.DEFAULT_LONG_PRESS_DELAY.toLong()

    private var shiftVisual = 0
    private var ctrlVisual = 0
    private var altVisual = 0

    private val typeMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = typeMedium
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        typeface = typeMedium
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = typeMedium
    }
    private val rectF = RectF()
    private val path = Path()

    private val uiHandler = Handler(Looper.getMainLooper())
    private val pointerStates = SparseArray<PointerState>()
    private val statePool = ArrayList<PointerState>(STATE_POOL_LIMIT)

    init {
        isHapticFeedbackEnabled = true
        isFocusable = false
    }

    private fun dp(v: Float): Float = v * density

    // ------------------------------------------------------------------ API

    fun bind(listener: Listener, prefs: SharedPreferences) {
        this.listener = listener
        this.prefs = prefs
        reloadSettings()
    }

    fun reloadSettings() {
        val p = prefs ?: return
        keyHeightDp = p.getInt(DevKeyPrefs.KEY_HEIGHT_DP, DevKeyPrefs.DEFAULT_KEY_HEIGHT_DP)
            .coerceIn(DevKeyPrefs.MIN_KEY_HEIGHT_DP, DevKeyPrefs.MAX_KEY_HEIGHT_DP)
        keyPopup = p.getBoolean(DevKeyPrefs.KEY_POPUP, true)
        bordersEnabled = p.getBoolean(DevKeyPrefs.KEY_BORDERS, false)
        hapticsEnabled = p.getBoolean(DevKeyPrefs.KEY_HAPTICS, true)
        swipesEnabled = p.getBoolean(DevKeyPrefs.KEY_SWIPES, true)
        spaceCursorEnabled = p.getBoolean(DevKeyPrefs.KEY_SPACE_CURSOR, true)
        longPressDelayMs = p.getInt(
            DevKeyPrefs.KEY_LONG_PRESS_DELAY,
            DevKeyPrefs.DEFAULT_LONG_PRESS_DELAY
        ).coerceIn(DevKeyPrefs.MIN_LONG_PRESS_DELAY, DevKeyPrefs.MAX_LONG_PRESS_DELAY).toLong()
        palette = KeyboardTheme.resolve(p, resources.configuration.uiMode)
        keyHeightPx = dp(keyHeightDp.toFloat())
        geometryDirty = true
        cacheDirty = true
        bgDirty = true
        requestLayout()
        invalidate()
    }

    fun setModifierVisuals(shift: Int, ctrl: Int, alt: Int) {
        if (shiftVisual == shift && ctrlVisual == ctrl && altVisual == alt) return
        shiftVisual = shift
        ctrlVisual = ctrl
        altVisual = alt
        cacheDirty = true
        invalidate()
    }

    /**
     * Switches between the large numeric dialpad (number/phone fields) and the
     * normal QWERTY shell (including text password fields). Always refreshes
     * geometry/cache and drops QWERTY pointer state so the previous layout
     * cannot stay stuck when focus moves from a text field to a PIN field.
     */
    fun setDialpadMode(enabled: Boolean) {
        val targetLayer = if (enabled) Layer.DIALPAD else Layer.SHELL
        val changed = dialpadMode != enabled || layer != targetLayer
        dialpadMode = enabled
        if (!changed) return
        resetTouchState()
        layer = targetLayer
        flatKeys = KeyboardLayouts.get(targetLayer).keys
        if (bounds.size < flatKeys.size * 4) bounds = FloatArray(flatKeys.size * 4)
        geometryDirty = true
        cacheDirty = true
        requestLayout()
        invalidate()
    }

    /** Drops every pointer and returns to the active layout (IME lifecycle reset). */
    fun resetSession() {
        resetTouchState()
        val targetLayer = if (dialpadMode) Layer.DIALPAD else Layer.SHELL
        layer = targetLayer
        flatKeys = KeyboardLayouts.get(targetLayer).keys
        if (bounds.size < flatKeys.size * 4) bounds = FloatArray(flatKeys.size * 4)
        geometryDirty = true
        cacheDirty = true
        requestLayout()
        invalidate()
    }

    // ---------------------------------------------------------- lifecycle

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val layerObject = KeyboardLayouts.get(layer)
        var rowScaleSum = 0f
        for (row in layerObject.rows) rowScaleSum += row.heightScale
        val gaps = (layerObject.rows.size - 1).coerceAtLeast(0)
        val totalHeight =
            (paddingPx * 2f + keyHeightPx * rowScaleSum + gapPx * gaps).roundToInt()
        setMeasuredDimension(width, totalHeight)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        geometryDirty = true
        cacheDirty = true
        bgDirty = true
    }

    override fun onDetachedFromWindow() {
        resetTouchState()
        cacheBitmap?.recycle()
        cacheBitmap = null
        cacheCanvas = null
        bgBitmap?.recycle()
        bgBitmap = null
        cacheDirty = true
        bgDirty = true
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------- drawing

    override fun onDraw(canvas: Canvas) {
        if (geometryDirty) rebuildGeometry()
        if (cacheDirty || cacheBitmap == null) rebuildCache()
        val bmp = cacheBitmap ?: return
        canvas.drawBitmap(bmp, 0f, 0f, null)

        var popupState: PointerState? = null
        var popupKey: KeySpec? = null
        var popupIndex = -1
        for (i in 0 until pointerStates.size()) {
            val state = pointerStates.valueAt(i)
            if (state.oneshot) {
                val hover = state.oneshotHoverIndex
                if (hover in flatKeys.indices) {
                    val key = flatKeys[hover]
                    drawKey(canvas, key, hover, pressed = true)
                    if (key.hasPopup) {
                        popupState = state
                        popupKey = key
                        popupIndex = hover
                    }
                }
                continue
            }
            val key = state.key ?: continue
            val index = state.keyIndex
            if (state.layerAtDown != layer || index !in flatKeys.indices) continue
            drawKey(canvas, key, index, pressed = true)
            if (key.hasPopup) {
                popupState = state
                popupKey = key
                popupIndex = index
            }
        }
        if (keyPopup && popupState != null && popupKey != null) {
            drawPopup(canvas, popupKey, popupIndex, popupState)
        }
    }

    private fun rebuildGeometry() {
        val width = width
        if (width <= 0) {
            geometryDirty = false
            return
        }
        val layerObject = KeyboardLayouts.get(layer)
        flatKeys = layerObject.keys
        if (bounds.size < flatKeys.size * 4) bounds = FloatArray(flatKeys.size * 4)
        val innerWidth = width - paddingPx * 2f
        var y = paddingPx
        var keyIndex = 0
        for (row in layerObject.rows) {
            val rowHeight = keyHeightPx * row.heightScale
            var totalWeight = 0f
            for (key in row.keys) totalWeight += key.weight
            val usable = innerWidth - gapPx * (row.keys.size - 1)
            var x = paddingPx
            for (key in row.keys) {
                val keyWidth = usable * (key.weight / totalWeight)
                val offset = keyIndex * 4
                bounds[offset] = x
                bounds[offset + 1] = y
                bounds[offset + 2] = x + keyWidth
                bounds[offset + 3] = y + rowHeight
                x += keyWidth + gapPx
                keyIndex++
            }
            y += rowHeight + gapPx
        }
        geometryDirty = false
        cacheDirty = true
    }

    private fun rebuildCache() {
        val width = width
        val height = height
        if (width <= 0 || height <= 0) return
        var bitmap = cacheBitmap
        if (bitmap == null || bitmap.width != width || bitmap.height != height) {
            bitmap?.recycle()
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            cacheBitmap = bitmap
            cacheCanvas = Canvas(bitmap)
        }
        if (bgDirty || bgBitmap == null || bgBitmap?.width != width || bgBitmap?.height != height) {
            rebuildBackgroundCache(width, height)
        }
        val canvas = cacheCanvas ?: return
        val background = bgBitmap
        if (background != null) {
            canvas.drawBitmap(background, 0f, 0f, null)
        } else {
            canvas.drawColor(palette.background)
        }
        val keys = flatKeys
        for (i in keys.indices) {
            drawKey(canvas, keys[i], i, pressed = false)
        }
        cacheDirty = false
    }

    /**
     * Static keyboard wallpaper cached once per size/theme: carbon dark fill,
     * faint tech grid, circuit traces and the glowing neon panel frame.
     * Rebuilt only on resize/theme change — never during typing.
     */
    private fun rebuildBackgroundCache(width: Int, height: Int) {
        var bitmap = bgBitmap
        if (bitmap == null || bitmap.width != width || bitmap.height != height) {
            bitmap?.recycle()
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bgBitmap = bitmap
        }
        val canvas = Canvas(bitmap)
        canvas.drawColor(palette.background)
        if (palette.cyber) drawCyberBackground(canvas, width, height)
        bgDirty = false
    }

    private fun drawCyberBackground(canvas: Canvas, width: Int, height: Int) {
        val p = palette
        val w = width.toFloat()
        val h = height.toFloat()

        // Subtle grid
        val step = dp(26f)
        path.reset()
        var gx = step
        while (gx < w) {
            path.moveTo(gx, 0f)
            path.lineTo(gx, h)
            gx += step
        }
        var gy = step
        while (gy < h) {
            path.moveTo(0f, gy)
            path.lineTo(w, gy)
            gy += step
        }
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = 1f
        strokePaint.color = withAlpha(p.accent, 16)
        canvas.drawPath(path, strokePaint)

        // Faint circuit traces with 45-degree bends
        val unit = dp(18f)
        val h1 = h * 0.30f
        val h2 = h * 0.62f
        val h3 = h * 0.84f
        path.reset()
        path.moveTo(0f, h1)
        path.lineTo(w * 0.16f, h1)
        path.lineTo(w * 0.16f + unit, h1 - unit)
        path.lineTo(w * 0.38f, h1 - unit)
        path.moveTo(w, h2)
        path.lineTo(w * 0.82f, h2)
        path.lineTo(w * 0.82f - unit, h2 + unit)
        path.lineTo(w * 0.58f, h2 + unit)
        path.moveTo(w * 0.30f, h)
        path.lineTo(w * 0.30f, h3)
        path.lineTo(w * 0.30f + unit * 0.7f, h3 - unit * 0.7f)
        path.lineTo(w * 0.50f, h3 - unit * 0.7f)
        path.lineTo(w * 0.50f + unit, h3)
        path.lineTo(w * 0.50f + unit, h)
        path.moveTo(0f, h * 0.12f)
        path.lineTo(w * 0.12f, h * 0.12f)
        path.lineTo(w * 0.12f + unit * 0.7f, h * 0.12f + unit * 0.7f)
        path.lineTo(w * 0.30f, h * 0.12f + unit * 0.7f)
        strokePaint.strokeWidth = dp(1.2f)
        strokePaint.color = withAlpha(p.accent, 30)
        canvas.drawPath(path, strokePaint)

        // Circuit pads (nodes)
        val padColor = withAlpha(p.accent, 62)
        val padCore = withAlpha(p.accent, 120)
        fillPaint.color = padColor
        val padR = dp(2.4f)
        canvas.drawCircle(w * 0.38f, h1 - unit, padR, fillPaint)
        canvas.drawCircle(w * 0.58f, h2 + unit, padR, fillPaint)
        canvas.drawCircle(w * 0.50f, h3 - unit * 0.7f, padR, fillPaint)
        canvas.drawCircle(w * 0.30f, h * 0.12f + unit * 0.7f, padR, fillPaint)
        fillPaint.color = padCore
        canvas.drawCircle(w * 0.38f, h1 - unit, padR * 0.4f, fillPaint)
        canvas.drawCircle(w * 0.58f, h2 + unit, padR * 0.4f, fillPaint)
        canvas.drawCircle(w * 0.50f, h3 - unit * 0.7f, padR * 0.4f, fillPaint)
        canvas.drawCircle(w * 0.30f, h * 0.12f + unit * 0.7f, padR * 0.4f, fillPaint)

        // Outer neon panel frame with layered glow
        val inset = dp(1.2f)
        val radius = dp(13f)
        rectF.set(inset, inset, w - inset, h - inset)
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = dp(8f)
        strokePaint.color = withAlpha(p.accent, 22)
        canvas.drawRoundRect(rectF, radius, radius, strokePaint)
        strokePaint.strokeWidth = dp(4.5f)
        strokePaint.color = withAlpha(p.accent, 52)
        canvas.drawRoundRect(rectF, radius, radius, strokePaint)
        strokePaint.strokeWidth = dp(1.6f)
        strokePaint.color = withAlpha(p.accent, 230)
        canvas.drawRoundRect(rectF, radius, radius, strokePaint)

        // Brighter tech corner brackets on the frame
        val b = dp(3.2f)
        val len = dp(16f)
        val r = radius * 0.72f
        path.reset()
        // top-left
        path.moveTo(inset + r, inset)
        path.lineTo(inset + len, inset)
        path.moveTo(inset, inset + r)
        path.lineTo(inset, inset + len)
        // top-right
        path.moveTo(w - inset - len, inset)
        path.lineTo(w - inset - r, inset)
        path.moveTo(w - inset, inset + r)
        path.lineTo(w - inset, inset + len)
        // bottom-left
        path.moveTo(inset + r, h - inset)
        path.lineTo(inset + len, h - inset)
        path.moveTo(inset, h - inset - len)
        path.lineTo(inset, h - inset - r)
        // bottom-right
        path.moveTo(w - inset - len, h - inset)
        path.lineTo(w - inset - r, h - inset)
        path.moveTo(w - inset, h - inset - len)
        path.lineTo(w - inset, h - inset - r)
        strokePaint.strokeWidth = b
        strokePaint.color = withAlpha(p.accent, 235)
        canvas.drawPath(path, strokePaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha shl 24)

    private fun drawKey(canvas: Canvas, key: KeySpec, index: Int, pressed: Boolean) {
        val p = palette
        val offset = index * 4
        val left = bounds[offset]
        val top = bounds[offset + 1]
        val right = bounds[offset + 2]
        val bottom = bounds[offset + 3]
        val width = right - left
        val height = bottom - top
        val centerX = (left + right) * 0.5f
        val centerY = (top + bottom) * 0.5f

        var background: Int
        var borderColor = 0
        var forceBorder = false
        var textColor: Int
        when (key.style) {
            KeyStyle.LETTER -> {
                background = if (pressed) p.pressedLetter else p.keyLetter
                borderColor = p.border
                textColor = p.textPrimary
            }
            KeyStyle.ACTION -> {
                background = if (pressed) p.pressedAction else p.keyAction
                borderColor = p.border
                textColor = p.textPrimary
            }
            KeyStyle.MODIFIER -> {
                background = if (pressed) p.pressedModifier else p.keyModifier
                borderColor = p.border
                textColor = p.textPrimary
            }
            KeyStyle.SYMBOL -> {
                background = if (pressed) p.pressedSymbol else p.keySymbol
                borderColor = p.keySymbolBorder
                textColor = if (p.dark) p.textPrimary else p.accentText
            }
            KeyStyle.ACTIVE -> {
                if (p.dark) {
                    background = if (pressed) p.pressedSymbol else p.keySymbol
                    textColor = p.accent
                } else {
                    background = if (pressed) p.pressedAccent else p.accent
                    textColor = p.onAccent
                }
                borderColor = p.accent
                forceBorder = true
            }
            KeyStyle.ENTER -> {
                background = if (pressed) p.pressedAccent else p.accent
                textColor = p.onAccent
            }
            KeyStyle.SPACE -> {
                background = if (pressed) p.pressedSpace else p.keySpace
                borderColor = p.border
                textColor = p.textMuted
            }
            else -> {
                background = if (pressed) p.pressedSymbol else p.keySymbol
                borderColor = p.keySymbolBorder
                textColor = if (p.dark) p.textPrimary else p.accentText
            }
        }

        if (key.isModifier) {
            var modVisual = when (key.action) {
                KeyAction.SHIFT -> shiftVisual
                KeyAction.CTRL -> ctrlVisual
                else -> altVisual
            }
            if (pressed && modVisual == 0) modVisual = 1
            when (modVisual) {
                1 -> {
                    background = if (pressed) p.pressedModifier else p.keyModifier
                    borderColor = p.accent
                    forceBorder = true
                    textColor = p.accent
                }
                2 -> {
                    background = p.accent
                    borderColor = 0
                    forceBorder = false
                    textColor = p.onAccent
                }
            }
        }

        if (p.cyber) {
            drawCyberKey(canvas, key, left, top, right, bottom, background, borderColor, pressed)
        } else {
            rectF.set(left, top, right, bottom)
            fillPaint.color = background
            canvas.drawRoundRect(rectF, radiusPx, radiusPx, fillPaint)
            if (bordersEnabled || forceBorder) {
                val borderWidth = dp(if (forceBorder && bordersEnabled) 1.3f else 1f)
                val inset = borderWidth * 0.5f
                rectF.set(left + inset, top + inset, right - inset, bottom - inset)
                strokePaint.color = borderColor
                strokePaint.strokeWidth = borderWidth
                strokePaint.style = Paint.Style.STROKE
                canvas.drawRoundRect(rectF, radiusPx - inset, radiusPx - inset, strokePaint)
            }
        }
        if (key.isModifier && modifierVisualOf(key) == 2) {
            // Lock underline bar: solid accent fill stays until tapped again.
            fillPaint.color = p.onAccent
            val barWidth = height * 0.26f
            val barHeight = height * 0.05f
            rectF.set(
                centerX - barWidth * 0.5f,
                bottom - height * 0.17f,
                centerX + barWidth * 0.5f,
                bottom - height * 0.17f + barHeight
            )
            canvas.drawRoundRect(rectF, barHeight, barHeight, fillPaint)
        }

        val special = key.style != KeyStyle.LETTER && key.style != KeyStyle.SYMBOL
        val brightFill = key.style == KeyStyle.ENTER ||
            (key.isModifier && modifierVisualOf(key) == 2)
        val iconColor = if (p.cyber && special && !brightFill) p.accent else textColor
        if (key.icon != KeyIcon.NONE) {
            if (key.text.isNotEmpty()) {
                // Icon + label combo (e.g. arrow + "Word"): glyph on the left,
                // ASCII label beside it — never depends on font symbol coverage.
                val iconCx = left + height * 0.58f
                drawIcon(canvas, key.icon, iconCx, centerY, height * 0.88f, iconColor)
                textPaint.typeface = typeMedium
                textPaint.textSize = height * 0.33f
                textPaint.color = textColor
                val textWidth = textPaint.measureText(key.text)
                val textCx = min(
                    iconCx + height * 0.40f + textWidth * 0.5f,
                    right - textWidth * 0.5f - dp(7f)
                )
                drawLabel(canvas, key.text, textCx, centerY, textPaint, glyphGlowColor(textColor))
            } else {
                drawIcon(canvas, key.icon, centerX, centerY, height, iconColor)
            }
        } else if (key.text.isNotEmpty()) {
            drawKeyText(canvas, key, centerX, centerY, width, height, textColor)
        }
        if (key.hint.isNotEmpty()) {
            drawHint(canvas, key, left, top, right, bottom, height)
        }
    }

    /**
     * Cyber-tech keycap: chamfered corners (angled cuts), dark green body,
     * neon green border with layered outer glow, and bright corner notches.
     * Special keys (actions/modifiers/arrows/space/enter...) get a thicker,
     * more dominant neon frame. Drawn with reusable Path/Paint — no per-draw
     * allocations after the layout cache exists.
     */
    private fun drawCyberKey(
        canvas: Canvas,
        key: KeySpec,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        background: Int,
        borderColor: Int,
        pressed: Boolean
    ) {
        val p = palette
        val w = right - left
        val height = bottom - top
        val special = key.style != KeyStyle.LETTER && key.style != KeyStyle.SYMBOL
        val minSide = min(w, height)
        val cut = min(minSide * 0.26f, dp(10f))
        val small = min(minSide * 0.10f, dp(3.5f))
        buildChamferPath(left, top, right, bottom, cut, small)

        // Outer neon glow (layered stroke, brighter while pressed)
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.color = withAlpha(p.accent, if (pressed) 125 else if (special) 62 else 32)
        strokePaint.strokeWidth = dp(if (pressed) 6f else if (special) 4.6f else 3.4f)
        canvas.drawPath(path, strokePaint)

        // Dark semi-transparent body
        fillPaint.color = background
        canvas.drawPath(path, fillPaint)

        // Neon border (thicker on special keys / while pressed)
        strokePaint.color = if (pressed) withAlpha(0x33FF77, 255) else {
            val bc = if (borderColor == 0) p.accent else borderColor
            withAlpha(bc, if (special) 255 else 205)
        }
        strokePaint.strokeWidth = dp(if (pressed) 2.3f else if (special) 1.8f else 1.1f)
        canvas.drawPath(path, strokePaint)

        // Tech notches parallel to the top-left / bottom-right chamfers
        val d = dp(2.2f) * 0.7071f
        path.reset()
        path.moveTo(left + cut * 0.80f + d, top + cut * 0.20f + d)
        path.lineTo(left + cut * 0.20f + d, top + cut * 0.80f + d)
        path.moveTo(right - cut * 0.20f - d, bottom - cut * 0.80f - d)
        path.lineTo(right - cut * 0.80f - d, bottom - cut * 0.20f - d)
        strokePaint.color = withAlpha(p.accent, if (pressed) 255 else if (special) 240 else 170)
        strokePaint.strokeWidth = dp(if (pressed || special) 1.6f else 1.1f)
        canvas.drawPath(path, strokePaint)
    }

    private fun buildChamferPath(left: Float, top: Float, right: Float, bottom: Float, cut: Float, small: Float) {
        path.reset()
        path.moveTo(left + cut, top)
        path.lineTo(right - small, top)
        path.lineTo(right, top + small)
        path.lineTo(right, bottom - cut)
        path.lineTo(right - cut, bottom)
        path.lineTo(left + small, bottom)
        path.lineTo(left, bottom - small)
        path.lineTo(left, top + cut)
        path.close()
    }

    private fun glyphGlowColor(textColor: Int): Int =
        if (palette.cyber && textColor != palette.onAccent) withAlpha(palette.accent, 96) else 0

    private fun modifierVisualOf(key: KeySpec): Int = when (key.action) {
        KeyAction.SHIFT -> shiftVisual
        KeyAction.CTRL -> ctrlVisual
        KeyAction.ALT -> altVisual
        else -> 0
    }

    private fun drawKeyText(
        canvas: Canvas,
        key: KeySpec,
        centerX: Float,
        centerY: Float,
        width: Float,
        height: Float,
        textColor: Int
    ) {
        textPaint.color = textColor
        textPaint.typeface = typeMedium
        val glow = glyphGlowColor(textColor)
        if (key.subLabel.isNotEmpty()) {
            val mainSize = if (key.text.length <= 4) height * 0.36f else height * 0.32f
            textPaint.textSize = mainSize
            drawLabel(canvas, key.text, centerX, centerY - height * 0.10f, textPaint, glow)
            textPaint.textSize = height * 0.21f
            textPaint.color = palette.textMuted
            drawCentered(canvas, key.subLabel, centerX, centerY + height * 0.24f, textPaint)
            return
        }
        var text = key.text
        if (key.uppercase && shiftVisual != 0) text = key.upperText
        val size = when {
            key.style == KeyStyle.SNIPPET -> snippetTextSize(key, width, height)
            key.uppercase -> height * 0.50f
            key.text.length == 1 -> height * 0.48f
            key.text.length == 2 -> height * 0.42f
            key.text.length <= 4 -> height * 0.42f
            else -> height * 0.35f
        }
        textPaint.textSize = size
        drawLabel(canvas, text, centerX, centerY, textPaint, glow)
    }

    private fun snippetTextSize(key: KeySpec, width: Float, height: Float): Float {
        val base = height * 0.36f
        textPaint.textSize = base
        val measured = textPaint.measureText(key.text)
        val available = width - dp(12f)
        if (measured <= available || measured <= 0f) return base
        return (base * available / measured).coerceAtLeast(height * 0.14f)
    }

    private fun drawHint(
        canvas: Canvas,
        key: KeySpec,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        height: Float
    ) {
        val p = palette
        hintPaint.color = when (key.style) {
            KeyStyle.SYMBOL, KeyStyle.SNIPPET -> p.hintOnSymbol
            else -> p.textHint
        }
        var size = height * 0.25f
        if (key.hint.length > 4) size = height * 0.19f
        hintPaint.textSize = size
        val available = (right - left) * 0.74f
        val measured = hintPaint.measureText(key.hint)
        if (measured > available && measured > 0f) {
            size = (size * available / measured).coerceAtLeast(height * 0.12f)
            hintPaint.textSize = size
        }
        val x = right - height * 0.11f
        val baseline = top + height * 0.11f - hintPaint.ascent()
        canvas.drawText(key.hint, x, baseline, hintPaint)
    }

    private fun drawCentered(canvas: Canvas, text: String, cx: Float, cy: Float, paint: Paint) {
        val baseline = cy - (paint.ascent() + paint.descent()) * 0.5f
        canvas.drawText(text, cx, baseline, paint)
    }

    /** Draws key label with a thin neon glow halo when [glowColor] is opaque. */
    private fun drawLabel(canvas: Canvas, text: String, cx: Float, cy: Float, paint: Paint, glowColor: Int) {
        if (glowColor != 0) {
            val fillColor = paint.color
            val prevStyle = paint.style
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.3f)
            paint.color = glowColor
            drawCentered(canvas, text, cx, cy, paint)
            paint.style = prevStyle
            paint.color = fillColor
        }
        drawCentered(canvas, text, cx, cy, paint)
    }

    // ---------------------------------------------------------------- icons

    private fun drawIcon(canvas: Canvas, icon: Int, cx: Float, cy: Float, h: Float, color: Int) {
        when (icon) {
            KeyIcon.SHIFT -> drawShiftIcon(canvas, cx, cy, h, color)
            KeyIcon.BACKSPACE -> drawBackspaceIcon(canvas, cx, cy, h, color)
            KeyIcon.ENTER -> drawEnterIcon(canvas, cx, cy, h, color)
            KeyIcon.GEAR -> drawGearIcon(canvas, cx, cy, h, color)
            KeyIcon.GLOBE -> drawGlobeIcon(canvas, cx, cy, h, palette.globe)
            KeyIcon.EDIT -> drawEditIcon(canvas, cx, cy, h, color)
            KeyIcon.SPACE -> drawSpaceIcon(canvas, cx, cy, h, color)
            KeyIcon.ARROW_LEFT -> drawArrowIcon(canvas, cx, cy, h, color, SWIPE_LEFT)
            KeyIcon.ARROW_UP -> drawArrowIcon(canvas, cx, cy, h, color, SWIPE_UP)
            KeyIcon.ARROW_DOWN -> drawArrowIcon(canvas, cx, cy, h, color, SWIPE_DOWN)
            KeyIcon.ARROW_RIGHT -> drawArrowIcon(canvas, cx, cy, h, color, SWIPE_RIGHT)
        }
    }

    /**
     * Arrow glyphs are drawn as vector paths instead of text: some device
     * fonts substitute ←↑↓→ with wrong glyphs, while Path drawing (like the
     * Shift/Backspace/Enter icons) always renders correctly.
     * [direction] is SWIPE_LEFT/RIGHT/UP/DOWN = the way the arrow points.
     */
    private fun drawArrowIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int, direction: Int) {
        strokeStyle(h * 0.08f, color)
        val shaft = h * 0.27f
        val head = h * 0.17f
        path.reset()
        when (direction) {
            SWIPE_LEFT -> {
                path.moveTo(cx + shaft, cy)
                path.lineTo(cx - shaft, cy)
                path.moveTo(cx - shaft, cy)
                path.lineTo(cx - shaft + head, cy - head)
                path.moveTo(cx - shaft, cy)
                path.lineTo(cx - shaft + head, cy + head)
            }
            SWIPE_RIGHT -> {
                path.moveTo(cx - shaft, cy)
                path.lineTo(cx + shaft, cy)
                path.moveTo(cx + shaft, cy)
                path.lineTo(cx + shaft - head, cy - head)
                path.moveTo(cx + shaft, cy)
                path.lineTo(cx + shaft - head, cy + head)
            }
            SWIPE_UP -> {
                path.moveTo(cx, cy + shaft)
                path.lineTo(cx, cy - shaft)
                path.moveTo(cx, cy - shaft)
                path.lineTo(cx - head, cy - shaft + head)
                path.moveTo(cx, cy - shaft)
                path.lineTo(cx + head, cy - shaft + head)
            }
            else -> { // SWIPE_DOWN
                path.moveTo(cx, cy - shaft)
                path.lineTo(cx, cy + shaft)
                path.moveTo(cx, cy + shaft)
                path.lineTo(cx - head, cy + shaft - head)
                path.moveTo(cx, cy + shaft)
                path.lineTo(cx + head, cy + shaft - head)
            }
        }
        canvas.drawPath(path, strokePaint)
    }

    private fun strokeStyle(width: Float, color: Int) {
        strokePaint.color = color
        strokePaint.strokeWidth = width
        strokePaint.style = Paint.Style.STROKE
    }

    private fun drawShiftIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        strokeStyle(h * 0.055f, color)
        path.reset()
        path.moveTo(cx, cy - h * 0.22f)
        path.lineTo(cx + h * 0.24f, cy + h * 0.02f)
        path.lineTo(cx + h * 0.085f, cy + h * 0.02f)
        path.lineTo(cx + h * 0.085f, cy + h * 0.20f)
        path.lineTo(cx - h * 0.085f, cy + h * 0.20f)
        path.lineTo(cx - h * 0.085f, cy + h * 0.02f)
        path.lineTo(cx - h * 0.24f, cy + h * 0.02f)
        path.close()
        canvas.drawPath(path, strokePaint)
    }

    private fun drawBackspaceIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        strokeStyle(h * 0.055f, color)
        val left = cx - h * 0.26f
        val right = cx + h * 0.24f
        val top = cy - h * 0.16f
        val bottom = cy + h * 0.16f
        val tag = cx - h * 0.07f
        path.reset()
        path.moveTo(tag, top)
        path.lineTo(right, top)
        path.lineTo(right, bottom)
        path.lineTo(tag, bottom)
        path.lineTo(left, cy)
        path.close()
        canvas.drawPath(path, strokePaint)
        path.reset()
        path.moveTo(cx - h * 0.02f, cy - h * 0.075f)
        path.lineTo(cx + h * 0.12f, cy + h * 0.075f)
        path.moveTo(cx + h * 0.12f, cy - h * 0.075f)
        path.lineTo(cx - h * 0.02f, cy + h * 0.075f)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawEnterIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        strokeStyle(h * 0.07f, color)
        path.reset()
        path.moveTo(cx + h * 0.17f, cy - h * 0.16f)
        path.lineTo(cx + h * 0.17f, cy + h * 0.06f)
        path.lineTo(cx - h * 0.18f, cy + h * 0.06f)
        path.moveTo(cx - h * 0.06f, cy - h * 0.07f)
        path.lineTo(cx - h * 0.19f, cy + h * 0.06f)
        path.lineTo(cx - h * 0.06f, cy + h * 0.19f)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawGearIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        strokeStyle(h * 0.05f, color)
        canvas.drawCircle(cx, cy, h * 0.15f, strokePaint)
        canvas.drawCircle(cx, cy, h * 0.045f, strokePaint)
        path.reset()
        var i = 0
        while (i < 8) {
            val angle = (Math.PI / 4.0) * i + Math.PI / 8.0
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            path.moveTo(cx + cosA * h * 0.15f, cy + sinA * h * 0.15f)
            path.lineTo(cx + cosA * h * 0.225f, cy + sinA * h * 0.225f)
            i++
        }
        canvas.drawPath(path, strokePaint)
    }

    private fun drawGlobeIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        strokeStyle(h * 0.045f, color)
        canvas.drawCircle(cx, cy, h * 0.20f, strokePaint)
        rectF.set(cx - h * 0.085f, cy - h * 0.20f, cx + h * 0.085f, cy + h * 0.20f)
        canvas.drawOval(rectF, strokePaint)
        path.reset()
        path.moveTo(cx - h * 0.20f, cy)
        path.lineTo(cx + h * 0.20f, cy)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawEditIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        strokeStyle(h * 0.05f, color)
        path.reset()
        path.moveTo(cx - h * 0.18f, cy + h * 0.18f)
        path.lineTo(cx - h * 0.15f, cy + h * 0.07f)
        path.lineTo(cx + h * 0.11f, cy - h * 0.19f)
        path.lineTo(cx + h * 0.21f, cy - h * 0.09f)
        path.lineTo(cx - h * 0.05f, cy + h * 0.17f)
        path.close()
        canvas.drawPath(path, strokePaint)
        path.reset()
        path.moveTo(cx + h * 0.05f, cy - h * 0.13f)
        path.lineTo(cx + h * 0.15f, cy - h * 0.03f)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawSpaceIcon(canvas: Canvas, cx: Float, cy: Float, h: Float, color: Int) {
        fillPaint.color = color
        val dotRadius = h * 0.036f
        val dotY = cy - h * 0.02f
        var i = 1
        while (i <= 3) {
            val d = h * (0.40f + 0.115f * i)
            canvas.drawCircle(cx - d, dotY, dotRadius, fillPaint)
            canvas.drawCircle(cx + d, dotY, dotRadius, fillPaint)
            i++
        }
        strokeStyle(h * 0.05f, color)
        path.reset()
        path.moveTo(cx - h * 0.28f, cy - h * 0.05f)
        path.lineTo(cx - h * 0.28f, cy + h * 0.06f)
        path.lineTo(cx + h * 0.28f, cy + h * 0.06f)
        path.lineTo(cx + h * 0.28f, cy - h * 0.05f)
        canvas.drawPath(path, strokePaint)
    }

    // ---------------------------------------------------------------- popup

    private fun drawPopup(canvas: Canvas, key: KeySpec, index: Int, state: PointerState) {
        val p = palette
        val offset = index * 4
        val left = bounds[offset]
        val top = bounds[offset + 1]
        val right = bounds[offset + 2]
        val keyWidth = right - left
        val bubbleHeight = keyHeightPx * 1.22f
        var label = if (key.uppercase) key.upperText else key.text
        if (state.longPressFired || state.flickFired) {
            label = if (key.action == KeyAction.PAIR) {
                key.text + key.arg
            } else if (key.hint.isNotEmpty()) {
                key.hint
            } else {
                label
            }
        }
        bubblePaint.textSize = if (label.length > 2) {
            keyHeightPx * 0.34f
        } else {
            keyHeightPx * 0.50f
        }
        bubblePaint.color = p.textPrimary
        val measured = bubblePaint.measureText(label)
        val bubbleWidth = max(keyWidth * 0.92f, max(bubbleHeight * 0.95f, measured + dp(22f)))
        val centerX = (left + right) * 0.5f
        var bubbleLeft = centerX - bubbleWidth * 0.5f
        bubbleLeft = bubbleLeft.coerceAtLeast(dp(2f))
        if (bubbleLeft + bubbleWidth > width - dp(2f)) {
            bubbleLeft = width - dp(2f) - bubbleWidth
        }
        val bubbleTop = (top - bubbleHeight * 0.86f).coerceAtLeast(dp(2f))
        val bubbleBottom = bubbleTop + bubbleHeight
        val popupRight = bubbleLeft + bubbleWidth
        val radius = radiusPx + dp(3f)
        if (p.cyber) {
            val cut = dp(9f)
            buildChamferPath(bubbleLeft, bubbleTop, popupRight, bubbleBottom, cut, dp(3f))
            strokePaint.style = Paint.Style.STROKE
            strokePaint.strokeWidth = dp(5f)
            strokePaint.color = withAlpha(p.accent, 80)
            canvas.drawPath(path, strokePaint)
            fillPaint.color = p.popupBackground
            canvas.drawPath(path, fillPaint)
            strokePaint.strokeWidth = dp(1.6f)
            strokePaint.color = p.popupBorder
            canvas.drawPath(path, strokePaint)
        } else {
            rectF.set(bubbleLeft, bubbleTop, popupRight, bubbleBottom)
            fillPaint.color = p.popupBackground
            canvas.drawRoundRect(rectF, radius, radius, fillPaint)
            strokePaint.color = p.popupBorder
            strokePaint.strokeWidth = dp(1f)
            strokePaint.style = Paint.Style.STROKE
            rectF.inset(dp(0.5f), dp(0.5f))
            canvas.drawRoundRect(rectF, radius, radius, strokePaint)
        }
        bubblePaint.color = p.textPrimary
        drawLabel(
            canvas, label, bubbleLeft + bubbleWidth * 0.5f, bubbleTop + bubbleHeight * 0.5f,
            bubblePaint, glyphGlowColor(p.textPrimary)
        )
    }

    // ------------------------------------------------------------- touching

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                handleDown(event.getPointerId(index), event.getX(index), event.getY(index))
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val count = event.pointerCount
                var i = 0
                while (i < count) {
                    val id = event.getPointerId(i)
                    if (pointerStates.get(id) != null) {
                        handleMove(id, event.getX(i), event.getY(i))
                    }
                    i++
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_UP -> {
                val index = event.actionIndex
                handleUp(event.getPointerId(index), event.getX(index), event.getY(index))
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                resetTouchState()
                return true
            }
        }
        return pointerStates.size() > 0
    }

    private fun handleDown(pointerId: Int, x: Float, y: Float) {
        pointerStates.get(pointerId)?.let { cancelPointer(it) }
        if (geometryDirty) rebuildGeometry()
        val index = findKeyIndexAt(x, y)
        if (index < 0) return
        val key = flatKeys[index]
        val state = obtainState(pointerId)
        state.reset()
        state.key = key
        state.keyIndex = index
        state.layerAtDown = layer
        val offset = index * 4
        state.left = bounds[offset]
        state.top = bounds[offset + 1]
        state.right = bounds[offset + 2]
        state.bottom = bounds[offset + 3]
        state.downX = x
        state.downY = y
        state.slideAnchorX = x
        pointerStates.put(pointerId, state)

        if (key.action == KeyAction.OPEN_CODE) {
            startOneshot(state)
            listener?.onKeyDown(key, pointerId)
            hapticTap()
            invalidate()
            return
        }

        listener?.onKeyDown(key, pointerId)
        if (pointerStates.get(pointerId) !== state) return
        hapticTap()
        scheduleTimers(state)
        invalidate()
    }

    private fun handleMove(pointerId: Int, x: Float, y: Float) {
        val state = pointerStates.get(pointerId) ?: return
        if (geometryDirty) rebuildGeometry()
        if (state.oneshot) {
            val insideSource = x >= state.sourceLeft && x < state.sourceRight &&
                y >= state.sourceTop && y < state.sourceBottom
            if (!insideSource) state.oneshotMovedOut = true
            val hover = if (insideSource) -1 else findKeyIndexAt(x, y)
            if (hover != state.oneshotHoverIndex) {
                state.oneshotHoverIndex = hover
                invalidate()
            }
            return
        }
        val key = state.key ?: return
        if (state.layerAtDown != layer) return
        val dx = x - state.downX
        val dy = y - state.downY

        if (key.hintIsLegend && !key.isLayerKey && !state.longPressFired && !state.flickFired) {
            val threshold = keyHeightPx * 0.55f
            if (dy > threshold && dy > abs(dx) * 1.2f) {
                if (listener?.onKeyFlick(key, pointerId) == true) {
                    state.flickFired = true
                    hapticLong()
                    invalidate()
                }
            }
        }

        if (key.action == KeyAction.SPACE && spaceCursorEnabled) {
            val step = dp(10f)
            val delta = x - state.slideAnchorX
            val vertical = abs(y - state.downY)
            if (vertical < keyHeightPx * 0.65f && abs(delta) >= step) {
                val direction = if (delta > 0f) 1 else -1
                val steps = (abs(delta) / step).toInt()
                for (s in 0 until steps) {
                    listener?.onSpaceSlide(key, direction, pointerId)
                }
                state.slideAnchorX += direction * steps * step
                state.slid = true
                invalidate()
            }
        }
    }

    private fun handleUp(pointerId: Int, x: Float, y: Float) {
        val state = pointerStates.get(pointerId) ?: return
        pointerStates.remove(pointerId)
        cancelStateCallbacks(state)
        if (geometryDirty) rebuildGeometry()
        if (state.oneshot) {
            finishOneshot(state)
            recycleState(state)
            invalidate()
            return
        }
        val key = state.key
        state.active = false
        if (key != null && !state.longPressFired && !state.flickFired && state.layerAtDown == layer) {
            val dx = x - state.downX
            val dy = y - state.downY
            var swiped = false
            val threshold = dp(22f)
            if (swipesEnabled && abs(dx) > abs(dy) * 1.3f && abs(dx) > threshold) {
                if (dx < 0f && (key.swipe and KeySwipe.LEFT) != 0) {
                    swiped = listener?.onKeySwipe(key, SWIPE_LEFT, pointerId) == true
                } else if (dx > 0f && (key.swipe and KeySwipe.RIGHT) != 0) {
                    swiped = listener?.onKeySwipe(key, SWIPE_RIGHT, pointerId) == true
                }
            } else if (swipesEnabled && !state.slid &&
                abs(dy) > abs(dx) * 1.2f && abs(dy) > threshold
            ) {
                if (dy < 0f && (key.swipe and KeySwipe.UP) != 0) {
                    swiped = listener?.onKeySwipe(key, SWIPE_UP, pointerId) == true
                }
            }
            if (!swiped) {
                if (key.isLayerKey) {
                    handleLayerKey(key)
                } else if (key.action != KeyAction.SPACE || !state.slid) {
                    listener?.onKeyUp(key, pointerId)
                }
            }
        }
        recycleState(state)
        invalidate()
    }

    private fun handleLayerKey(key: KeySpec) {
        when (key.action) {
            KeyAction.LAYER_123 -> switchLayer(Layer.DIGITS, null)
            KeyAction.LAYER_NAV -> switchLayer(if (layer == Layer.NAV) Layer.SHELL else Layer.NAV, null)
            KeyAction.LAYER_FN -> switchLayer(if (layer == Layer.FN) Layer.SHELL else Layer.FN, null)
            KeyAction.LAYER_ABC -> switchLayer(Layer.SHELL, null)
            KeyAction.LAYER_CODE -> switchLayer(Layer.CODE, null)
            else -> Unit
        }
    }

    private fun startOneshot(state: PointerState) {
        state.oneshot = true
        state.sourceLeft = state.left
        state.sourceTop = state.top
        state.sourceRight = state.right
        state.sourceBottom = state.bottom
        state.oneshotHoverIndex = -1
        state.oneshotMovedOut = false
        state.key = null
        switchLayerKeep(state, Layer.CODE)
    }

    private fun finishOneshot(state: PointerState) {
        val hover = state.oneshotHoverIndex
        val pointerId = state.pointerId
        if (hover in flatKeys.indices) {
            val key = flatKeys[hover]
            listener?.onKeyDown(key, pointerId)
            listener?.onKeyUp(key, pointerId)
            switchLayer(Layer.SHELL, null)
        } else if (state.oneshotMovedOut) {
            switchLayer(Layer.SHELL, null)
        }
        // Release without leaving the {} key simply stays on the Code layer.
    }

    private fun switchLayer(newLayer: Layer, keepState: PointerState?) {
        if (layer == newLayer && keepState == null) return
        switchLayerKeep(keepState, newLayer)
    }

    private fun switchLayerKeep(keepState: PointerState?, newLayer: Layer) {
        val toCancel = ArrayList<PointerState>(pointerStates.size())
        for (i in 0 until pointerStates.size()) {
            val state = pointerStates.valueAt(i)
            if (state !== keepState) toCancel.add(state)
        }
        for (state in toCancel) cancelPointer(state)
        layer = newLayer
        flatKeys = KeyboardLayouts.get(newLayer).keys
        if (bounds.size < flatKeys.size * 4) bounds = FloatArray(flatKeys.size * 4)
        geometryDirty = true
        cacheDirty = true
        listener?.onLayerChanged(newLayer)
        requestLayout()
        invalidate()
    }

    private fun scheduleTimers(state: PointerState) {
        val key = state.key ?: return
        if (key.action == KeyAction.LAYER_123 || key.hintIsLegend || key.longPress != null) {
            val longPress = state.longPressRunnable ?: Runnable {
                val pointerId = state.pointerId
                if (pointerStates.get(pointerId) !== state) return@Runnable
                if (state.longPressFired || state.flickFired) return@Runnable
                val currentKey = state.key ?: return@Runnable
                when {
                    currentKey.action == KeyAction.LAYER_123 -> {
                        state.longPressFired = true
                        switchLayer(Layer.NUMPAD, null)
                        hapticLong()
                    }
                    currentKey.longPress != null -> {
                        state.longPressFired = true
                        switchLayer(Layer.MACROS, null)
                        hapticLong()
                    }
                    listener?.onKeyLongPress(currentKey, pointerId) == true -> {
                        state.longPressFired = true
                        hapticLong()
                        invalidate()
                    }
                }
            }.also { state.longPressRunnable = it }
            uiHandler.postDelayed(longPress, longPressDelayMs)
        }
        if (key.repeatable) {
            val repeat = state.repeatRunnable ?: RepeatRunnable(state).also { state.repeatRunnable = it }
            uiHandler.postDelayed(repeat, REPEAT_DELAY_MS)
        }
    }

    private fun findKeyIndexAt(x: Float, y: Float): Int {
        val count = flatKeys.size
        var i = 0
        while (i < count) {
            val offset = i * 4
            if (x >= bounds[offset] && x < bounds[offset + 2] &&
                y >= bounds[offset + 1] && y < bounds[offset + 3]
            ) {
                return i
            }
            i++
        }
        return -1
    }

    private fun resetTouchState() {
        val states = ArrayList<PointerState>(pointerStates.size())
        for (i in 0 until pointerStates.size()) {
            states.add(pointerStates.valueAt(i))
        }
        pointerStates.clear()
        uiHandler.removeCallbacksAndMessages(null)
        for (state in states) {
            state.active = false
            cancelStateCallbacks(state)
            state.key?.let { listener?.onKeyCancel(it, state.pointerId) }
            recycleState(state)
        }
    }

    private fun cancelPointer(state: PointerState) {
        if (pointerStates.get(state.pointerId) === state) {
            pointerStates.remove(state.pointerId)
        }
        state.active = false
        cancelStateCallbacks(state)
        state.key?.let { listener?.onKeyCancel(it, state.pointerId) }
        recycleState(state)
    }

    private fun cancelStateCallbacks(state: PointerState) {
        state.longPressRunnable?.let { uiHandler.removeCallbacks(it) }
        state.repeatRunnable?.let { uiHandler.removeCallbacks(it) }
    }

    private fun obtainState(pointerId: Int): PointerState {
        val state = if (statePool.isNotEmpty()) {
            statePool.removeAt(statePool.size - 1)
        } else {
            PointerState()
        }
        state.pointerId = pointerId
        return state
    }

    private fun recycleState(state: PointerState) {
        state.key = null
        state.oneshot = false
        if (statePool.size < STATE_POOL_LIMIT) {
            statePool.add(state)
        }
    }

    private fun hapticTap() {
        if (hapticsEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun hapticLong() {
        if (hapticsEnabled) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private companion object {
        private const val STATE_POOL_LIMIT = 10
        private const val REPEAT_DELAY_MS = 400L
        private const val REPEAT_INTERVAL_MS = 50L
        private const val SWIPE_LEFT = -1
        private const val SWIPE_RIGHT = 1
        private const val SWIPE_UP = 2
        private const val SWIPE_DOWN = 3
        private const val GAP_DP = 4f
        private const val PADDING_DP = 5f
        private const val KEY_RADIUS_DP = 8f
    }
}
