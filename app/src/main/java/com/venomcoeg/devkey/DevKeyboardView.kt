package com.venomcoeg.devkey

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.SparseArray
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/**
 * Root keyboard view that owns the whole key touch pipeline.
 *
 * Pointers are tracked by pointerId (ACTION_POINTER_DOWN / ACTION_POINTER_UP),
 * so a second thumb is handled immediately while the first thumb is still
 * down. Long-press and repeat timers are kept per pointer and cancelled as
 * soon as that pointer lifts, slides off its key, or the IME resets its
 * window/session.
 */
class DevKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    interface Listener {
        /** Called immediately when a pointer lands on a key. */
        fun onKeyDown(key: View, pointerId: Int)

        /** Called when a pointer lifts on the same key without a long press. */
        fun onKeyUp(key: View, pointerId: Int)

        /** Called when the long-press timer fires. Return true if consumed. */
        fun onKeyLongPress(key: View, pointerId: Int): Boolean

        /** Called for each repeat tick (backspace key repeat). */
        fun onKeyRepeat(key: View, pointerId: Int)
    }

    private class KeyConfig(
        val longPressDelayMs: Long = 0L,
        val repeatDelayMs: Long = 0L,
        val repeatIntervalMs: Long = 0L
    )

    /**
     * Reusable per-pointer state. Instances are pooled so fast typing does
     * not allocate a fresh state object and timer Runnable on every key tap
     * (fewer GC pauses while typing).
     */
    private inner class PointerState {
        var pointerId: Int = -1
        lateinit var key: View
        lateinit var config: KeyConfig
        var left = 0f
        var top = 0f
        var right = 0f
        var bottom = 0f
        var longPressFired = false
        // Created lazily only for keys that opt in to long-press/repeat and
        // kept for reuse with the pooled state.
        var longPressRunnable: Runnable? = null
        var repeatRunnable: RepeatRunnable? = null

        fun bind(pointerId: Int, key: View, config: KeyConfig) {
            this.pointerId = pointerId
            this.key = key
            this.config = config
            longPressFired = false
        }
    }

    private inner class RepeatRunnable(private val state: PointerState) : Runnable {
        override fun run() {
            val pointerId = state.pointerId
            if (pointerStates.get(pointerId) !== state) return
            listener?.onKeyRepeat(state.key, pointerId)
            if (pointerStates.get(pointerId) === state) {
                handler.postDelayed(this, state.config.repeatIntervalMs)
            }
        }
    }

    private var listener: Listener? = null
    private val handler = Handler(Looper.getMainLooper())
    private val keyConfigs = HashMap<View, KeyConfig>()
    private val pointerStates = SparseArray<PointerState>()
    private val statePool = ArrayList<PointerState>(STATE_POOL_LIMIT)
    private val pressCounts = HashMap<View, Int>()
    private var pendingDownKey: View? = null

    fun setKeyListener(listener: Listener?) {
        this.listener = listener
    }

    fun clearKeys() {
        resetTouchState()
        keyConfigs.clear()
    }

    /**
     * Registers a touch target. Keys without timing values only fire
     * onKeyDown/onKeyUp; long-press and repeat are opt-in per key.
     */
    fun registerKey(
        key: View,
        longPressDelayMs: Long = 0L,
        repeatDelayMs: Long = 0L,
        repeatIntervalMs: Long = 0L
    ) {
        keyConfigs[key] = KeyConfig(longPressDelayMs, repeatDelayMs, repeatIntervalMs)
    }

    /**
     * Drops every active pointer, pending long-press/repeat runnable and
     * pressed visual. Safe to call from any IME lifecycle callback.
     */
    fun resetTouchState() {
        for (i in 0 until pointerStates.size()) {
            cancelPointerCallbacks(pointerStates.valueAt(i))
        }
        handler.removeCallbacksAndMessages(null)
        pointerStates.clear()
        // Keep pooled states; they are idle once callbacks were cancelled.
        pendingDownKey = null
        if (pressCounts.isNotEmpty()) {
            for (key in pressCounts.keys) {
                if (key.isPressed) key.isPressed = false
            }
            pressCounts.clear()
        }
    }

    override fun onDetachedFromWindow() {
        resetTouchState()
        super.onDetachedFromWindow()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Take over only when the touch starts on a registered key.
                // Touches on the emoji grid/ScrollView stay with the children
                // so scrolling and emoji tap handling keep working.
                val key = findTargetAt(ev.x, ev.y)
                pendingDownKey = key
                return key != null
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = ev.actionIndex
                val key = findTargetAt(ev.getX(index), ev.getY(index))
                pendingDownKey = key
                return key != null
            }
            else -> {
                // A gesture owned by a child (emoji grid) must keep receiving
                // its moves so scrolling works even while another pointer is
                // holding a key. Key gestures are already routed to
                // onTouchEvent once ACTION_DOWN is intercepted.
                pendingDownKey = null
                return false
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val pointerId = event.getPointerId(index)
                val x = event.getX(index)
                val y = event.getY(index)
                // Reuse the hit-test result from onInterceptTouchEvent for this
                // event so a key press only walks the view tree once.
                val key = pendingDownKey ?: findTargetAt(x, y)
                pendingDownKey = null
                if (key != null) {
                    handlePointerDown(pointerId, key)
                    return true
                }
                return pointerStates.size() > 0
            }
            MotionEvent.ACTION_MOVE -> {
                val count = event.pointerCount
                for (i in 0 until count) {
                    val pointerId = event.getPointerId(i)
                    val state = pointerStates.get(pointerId) ?: continue
                    val x = event.getX(i)
                    val y = event.getY(i)
                    if (x < state.left || x >= state.right || y < state.top || y >= state.bottom) {
                        // Finger slid to another key/area: cancel this
                        // pointer's press and timers immediately.
                        cancelPointer(state)
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_UP -> {
                val index = event.actionIndex
                handlePointerUp(
                    event.getPointerId(index),
                    event.getX(index),
                    event.getY(index)
                )
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                resetTouchState()
                return true
            }
        }
        return pointerStates.size() > 0
    }

    private fun handlePointerDown(pointerId: Int, key: View) {
        pointerStates.get(pointerId)?.let { cancelPointer(it) }
        val config = keyConfigs[key] ?: return
        val state = obtainState(pointerId, key, config)
        fillBoundsInRoot(key, state)
        pointerStates.put(pointerId, state)

        setKeyPressed(key, true)
        // Commit / fire the key action first so text reaches the editor as
        // early as possible; haptic feedback must not delay it.
        listener?.onKeyDown(key, pointerId)

        // The listener may have reset touch state (for example when a key
        // changes the visible panel); do not vibrate or schedule timers for
        // a dead pointer.
        if (pointerStates.get(pointerId) !== state) return

        // Light, non-blocking haptic on key down (respects system haptic
        // settings); long-press still fires its own stronger feedback.
        key.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

        if (config.longPressDelayMs > 0L) {
            val longPress = state.longPressRunnable ?: Runnable {
                val activePointerId = state.pointerId
                if (pointerStates.get(activePointerId) !== state) return@Runnable
                if (state.longPressFired) return@Runnable
                if (listener?.onKeyLongPress(state.key, activePointerId) == true) {
                    state.longPressFired = true
                }
            }.also { state.longPressRunnable = it }
            handler.postDelayed(longPress, config.longPressDelayMs)
        }
        if (config.repeatDelayMs > 0L) {
            val repeat = state.repeatRunnable ?: RepeatRunnable(state).also {
                state.repeatRunnable = it
            }
            handler.postDelayed(repeat, config.repeatDelayMs)
        }
    }

    private fun obtainState(pointerId: Int, key: View, config: KeyConfig): PointerState {
        val state = if (statePool.isNotEmpty()) {
            statePool.removeAt(statePool.size - 1)
        } else {
            PointerState()
        }
        state.bind(pointerId, key, config)
        return state
    }

    private fun recycleState(state: PointerState) {
        if (statePool.size < STATE_POOL_LIMIT) {
            statePool.add(state)
        }
    }

    private fun handlePointerUp(pointerId: Int, x: Float, y: Float) {
        val state = pointerStates.get(pointerId) ?: return
        pointerStates.remove(pointerId)
        cancelPointerCallbacks(state)
        setKeyPressed(state.key, false)
        val insideKey = x >= state.left && x < state.right &&
            y >= state.top && y < state.bottom
        if (insideKey && !state.longPressFired) {
            listener?.onKeyUp(state.key, pointerId)
        }
        recycleState(state)
    }

    private fun cancelPointer(state: PointerState) {
        if (pointerStates.get(state.pointerId) !== state) return
        pointerStates.remove(state.pointerId)
        cancelPointerCallbacks(state)
        setKeyPressed(state.key, false)
        recycleState(state)
    }

    private fun cancelPointerCallbacks(state: PointerState) {
        state.longPressRunnable?.let { handler.removeCallbacks(it) }
        state.repeatRunnable?.let { handler.removeCallbacks(it) }
    }

    private fun setKeyPressed(key: View, pressed: Boolean) {
        if (pressed) {
            val count = pressCounts[key] ?: 0
            pressCounts[key] = count + 1
            if (count == 0 && !key.isPressed) key.isPressed = true
        } else {
            val count = pressCounts[key] ?: return
            if (count <= 1) {
                pressCounts.remove(key)
                if (key.isPressed) key.isPressed = false
            } else {
                pressCounts[key] = count - 1
            }
        }
    }

    private fun fillBoundsInRoot(key: View, state: PointerState) {
        var left = key.left.toFloat()
        var top = key.top.toFloat()
        var right = key.right.toFloat()
        var bottom = key.bottom.toFloat()
        var current: View = key
        while (true) {
            val parent = current.parent as? View ?: break
            // Stop before adding this view's own offset: MotionEvent
            // coordinates in onTouchEvent are relative to this view.
            if (parent === this) break
            val offsetX = parent.left - parent.scrollX
            val offsetY = parent.top - parent.scrollY
            left += offsetX
            top += offsetY
            right += offsetX
            bottom += offsetY
            current = parent
        }
        state.left = left
        state.top = top
        state.right = right
        state.bottom = bottom
    }

    private fun findTargetAt(x: Float, y: Float): View? = findTargetIn(this, x, y)

    private fun findTargetIn(group: ViewGroup, x: Float, y: Float): View? {
        for (i in group.childCount - 1 downTo 0) {
            val child = group.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            // Emoji cells are normal clickable views, not registered keys.
            // Skip the scroll container instead of walking ~100 cells on
            // every touch down; its top-bar buttons are siblings and stay
            // reachable through the normal path.
            if (child.id == R.id.emoji_scroll) continue
            val childX = x + group.scrollX - child.left
            val childY = y + group.scrollY - child.top
            if (childX < 0f || childY < 0f ||
                childX >= child.width.toFloat() || childY >= child.height.toFloat()
            ) {
                continue
            }
            if (child is ViewGroup) {
                val hit = findTargetIn(child, childX, childY)
                if (hit != null) return hit
            }
            if (keyConfigs.containsKey(child)) return child
        }
        return null
    }

    private companion object {
        private const val STATE_POOL_LIMIT = 10
    }
}
