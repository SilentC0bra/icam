package app.icam.camera

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/** Keep a single pointer from DOWN through the hold and finish on UP or cancellation. */
internal class HoldGesture(
    private val canHold: () -> Boolean,
    private val begin: (View) -> Boolean,
    private val move: (Float) -> Unit = {},
    private val finish: () -> Unit,
) : View.OnTouchListener {
    private var target: View? = null
    private var id = -1
    private var x = 0f
    private var y = 0f
    private var active = false
    private var held = false
    private var canceled = false
    private val detect = Runnable {
        val view = target ?: return@Runnable
        if (!canceled && view.isEnabled && view.isShown && canHold()) {
            held = true
            active = begin(view)
            view.isPressed = false
        }
    }

    fun cancel() = stop(false)

    private fun stop(tap: Boolean) {
        val view = target ?: return
        view.removeCallbacks(detect)
        view.isPressed = false
        val wasActive = active
        val click = tap && !canceled && !held && view.isEnabled && view.isShown
        target = null
        id = -1
        active = false
        held = false
        canceled = false
        if (wasActive) finish()
        if (click) view.performClick()
    }

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stop(false)
                if (!v.isEnabled) return false
                target = v
                id = e.getPointerId(0)
                x = e.rawX
                y = e.rawY
                v.isPressed = true
                if (canHold()) v.postDelayed(detect, ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }
            MotionEvent.ACTION_MOVE -> if (target === v && id == e.getPointerId(0)) {
                val dx = e.rawX - x
                val slop = ViewConfiguration.get(v.context).scaledTouchSlop
                if (active) move(dx)
                else if (abs(dx) > slop || abs(e.rawY - y) > slop) {
                    canceled = true
                    v.removeCallbacks(detect)
                    v.isPressed = false
                }
            }
            MotionEvent.ACTION_UP -> if (target === v) stop(true)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> if (target === v) stop(false)
        }
        return true
    }
}
