package app.icam.camera

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** One touch surface for the pill; preset children keep their accessible click actions. */
internal class ZoomStrip(
    context:Context,
    private val canOpen:()->Boolean,
    private val open:()->Boolean,
    private val slide:(Float)->Unit,
    private val close:()->Unit,
):LinearLayout(context) {
    private var pointer=-1
    private var preset:View?=null
    private var downX=0f
    private var downY=0f
    private var originX=0f
    private var active=false
    private var ignored=false
    private val slop=maxOf(ViewConfiguration.get(context).scaledTouchSlop,context.dp(10))
    private val openAfterHold=Runnable { if(pointer!=-1&&!ignored&&canOpen()) startDial(downX) }

    init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onInterceptTouchEvent(event:MotionEvent) = true

    private fun startDial(origin:Float) {
        removeCallbacks(openAfterHold)
        originX=origin
        active=open()
        if(active) preset?.isPressed=false
    }

    fun cancelGesture() = endGesture(false)

    private fun endGesture(tap:Boolean) {
        removeCallbacks(openAfterHold)
        val button=preset
        button?.isPressed=false
        val wasActive=active
        val click=tap&&!ignored&&!wasActive&&button?.isEnabled==true
        pointer=-1; preset=null; active=false; ignored=false
        if(wasActive) close()
        if(click) button?.performClick()
    }

    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(!isEnabled) return false
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                endGesture(false)
                pointer=event.getPointerId(0)
                downX=event.rawX; downY=event.rawY; originX=downX
                val x=event.x; val y=event.y
                preset=(0 until childCount).map(::getChildAt).firstOrNull {
                    it.isEnabled && x>=it.left && x<it.right && y>=it.top && y<it.bottom
                }
                preset?.isPressed=true
                if(canOpen()) postDelayed(openAfterHold,OPEN_DELAY_MS)
            }
            MotionEvent.ACTION_MOVE -> if(pointer==event.getPointerId(0)&&!ignored) {
                if(active) slide(event.rawX-originX) else {
                    val dx=abs(event.rawX-downX); val dy=abs(event.rawY-downY)
                    if(dx>=slop&&dx>dy*1.3f&&canOpen()) {
                        // A clear sideways drag need not wait; begin at the current optical ratio.
                        startDial(event.rawX)
                    } else if(dy>=slop || dx>=slop) {
                        ignored=true; preset?.isPressed=false; removeCallbacks(openAfterHold)
                    }
                }
            }
            MotionEvent.ACTION_UP -> if(pointer==event.getPointerId(0)) {
                if(active) slide(event.rawX-originX)
                val stillNear=abs(event.rawX-downX)<slop && abs(event.rawY-downY)<slop
                endGesture(stillNear)
            }
            MotionEvent.ACTION_POINTER_DOWN,MotionEvent.ACTION_CANCEL -> endGesture(false)
        }
        return true
    }

    override fun onDetachedFromWindow() {
        cancelGesture()
        super.onDetachedFromWindow()
    }

    companion object { const val OPEN_DELAY_MS=180L }
}

internal fun TextView.styleZoomPreset(chosen:Boolean) {
    val palette=context.camTheme
    setTextColor(if(chosen) palette.accent else palette.text)
    background=if(chosen) palette.surface(context,22,true) else null
}
