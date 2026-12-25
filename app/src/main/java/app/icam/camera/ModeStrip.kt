package app.icam.camera

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign

/** Positions labels continuously in mode units, and changes the camera only after snapping. */
internal class ModeStrip(context: Context, private val selected: (String) -> Boolean) : FrameLayout(context) {
    private val direction=if(context.camRtl) -1f else 1f
    private val palette=context.camTheme
    private val capsule=View(context).apply {
        background=palette.surface(context,22,true)
        importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val config=ViewConfiguration.get(context)
    private val labels=ArrayList<TextView>()
    private var keys=emptyList<String>()
    private var selectedIndex=0
    private var position=0f
    private var animator:ValueAnimator?=null
    private var allowed=false
    private var downX=0f
    private var downY=0f
    private var dragStart=0f
    private var dragging=false
    private var pointer=MotionEvent.INVALID_POINTER_ID
    private var velocity:VelocityTracker?=null
    private var lastFrame=0f
    val isMoving get()=dragging || animator!=null
    private val step get()=max(1f,(width-context.dp(6))/3f)

    init {
        background=palette.surface(context,27)
        clipChildren=true; clipToOutline=true; outlineProvider=android.view.ViewOutlineProvider.BACKGROUND
        isFocusable=true; setWillNotDraw(false)
        contentDescription=context.word("Camera modes")
        addView(capsule)
    }

    fun sync(newKeys:List<String>, current:String, interactive:Boolean) {
        val index=newKeys.indexOf(current).coerceAtLeast(0)
        if(keys!=newKeys || selectedIndex!=index) {
            stopAnimation(); stopTouch(); selectedIndex=index; position=index.toFloat()
            if(keys!=newKeys) {
                labels.forEach(::removeView); labels.clear(); keys=newKeys.toList()
                keys.forEachIndexed { i,key ->
                    val label=context.label(key,if(key in listOf("PORTRAIT","DOCS","NIGHT")) 9f else 11f).apply {
                        maxLines=1; letterSpacing=.055f
                        contentDescription=context.word(if(key=="PANO") "Panorama" else key)
                        isFocusable=true
                        setOnClickListener { if(allowed) snap(i,true) }
                    }
                    labels.add(label); addView(label)
                }
                requestLayout()
            }
        }
        if(!interactive && allowed && (dragging||animator!=null)) {
            stopAnimation(); stopTouch(); position=selectedIndex.toFloat()
        }
        allowed=interactive
        labels.forEachIndexed { i,v ->
            v.isEnabled=interactive
            if(v.isSelected!=(i==selectedIndex)) v.isSelected=i==selectedIndex
        }
        updatePositions()
    }

    fun stepBy(delta:Int) {
        if(allowed&&keys.isNotEmpty()) snap((selectedIndex+delta).coerceIn(keys.indices),true)
    }

    override fun onMeasure(wSpec:Int,hSpec:Int) {
        val w=MeasureSpec.getSize(wSpec); val h=MeasureSpec.getSize(hSpec)
        setMeasuredDimension(w,h)
        val cell=max(1,((w-context.dp(6))/3f).roundToInt())
        val exact=MeasureSpec.EXACTLY
        val labelHeight=minOf(context.dp(42),h)
        labels.forEach { it.measure(MeasureSpec.makeMeasureSpec(cell,exact),MeasureSpec.makeMeasureSpec(labelHeight,exact)) }
        capsule.measure(MeasureSpec.makeMeasureSpec(cell+context.dp(2),exact),MeasureSpec.makeMeasureSpec(minOf(context.dp(39),h),exact))
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        val cx=width/2; val cy=height/2
        fun center(v:View){
            val x=cx-v.measuredWidth/2; val y=cy-v.measuredHeight/2
            v.layout(x,y,x+v.measuredWidth,y+v.measuredHeight)
        }
        center(capsule); labels.forEach(::center); updatePositions()
    }
    private fun updatePositions() {
        capsule.visibility=if(keys.isEmpty()) INVISIBLE else VISIBLE
        labels.forEachIndexed { i,v ->
            val delta=i-position
            val proximity=(1f-abs(delta)).coerceIn(0f,1f)
            v.translationX=delta*step*direction
            v.scaleX=.93f+.075f*proximity; v.scaleY=v.scaleX
            v.alpha=(1f-max(0f,abs(delta)-.96f)*.34f).coerceIn(.35f,1f)
            val accessible=abs(delta)<=1.1f
            if(v.importantForAccessibility!=(if(accessible) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO))
                v.importantForAccessibility=if(accessible) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
            val color=mix(palette.text,palette.accent,proximity)
            if(v.currentTextColor!=color) v.setTextColor(color)
        }
        lastFrame=position
    }
    private fun mix(a:Int,b:Int,f:Float):Int {
        fun c(aa:Int,bb:Int)=(aa+(bb-aa)*f).roundToInt()
        return Color.rgb(c(Color.red(a),Color.red(b)),c(Color.green(a),Color.green(b)),c(Color.blue(a),Color.blue(b)))
    }
    override fun onInterceptTouchEvent(event:MotionEvent):Boolean {
        if(!allowed||keys.size<2) return false
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_MOVE -> {
                val at=event.findPointerIndex(pointer)
                if(at<0) return false
                val dx=event.getX(at)-downX
                if(!dragging && abs(dx)>config.scaledTouchSlop && abs(dx)>abs(event.getY(at)-downY)) {
                    dragging=true
                    stopAnimation(); dragStart=position
                    downX+=config.scaledTouchSlop*dx.sign
                    parent?.requestDisallowInterceptTouchEvent(true)
                    drag(event); return true
                }
            }
            MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> if(!dragging) stopTouch()
        }
        return dragging
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(!allowed||keys.size<2) return false
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { begin(event); return true }
            MotionEvent.ACTION_MOVE -> {
                val at=event.findPointerIndex(pointer)
                if(at<0) return true
                val dx=event.getX(at)-downX
                if(!dragging&&abs(dx)>config.scaledTouchSlop&&abs(dx)>abs(event.getY(at)-downY)) {
                    dragging=true; stopAnimation(); dragStart=position; downX+=config.scaledTouchSlop*dx.sign
                }
                if(dragging) drag(event)
            }
            MotionEvent.ACTION_UP -> {
                if(dragging) {
                    velocity?.addMovement(event)
                    velocity?.computeCurrentVelocity(1000,config.scaledMaximumFlingVelocity.toFloat())
                    val pxs=velocity?.getXVelocity(pointer) ?: 0f
                    val projection=if(abs(pxs)>=config.scaledMinimumFlingVelocity) (-pxs*.10f/step*direction).coerceIn(-.85f,.85f) else 0f
                    val next=(position+projection).roundToInt().coerceIn(keys.indices)
                    stopTouch(); snap(next,true)
                } else {
                    val index=(position+(event.x-width/2f)/step*direction).roundToInt().coerceIn(keys.indices)
                    stopTouch(); performClick(); snap(index,true)
                }
            }
            MotionEvent.ACTION_CANCEL -> { stopTouch(); snap(selectedIndex,false) }
            MotionEvent.ACTION_POINTER_UP -> if(event.getPointerId(event.actionIndex)==pointer){ stopTouch(); snap(selectedIndex,false) }
        }
        return true
    }
    override fun performClick():Boolean { super.performClick(); return true }
    private fun begin(e:MotionEvent) {
        stopTouch()
        pointer=e.getPointerId(0); downX=e.x; downY=e.y; dragStart=position
        velocity=VelocityTracker.obtain().also { it.addMovement(e) }
    }
    private fun drag(event:MotionEvent) {
        val at=event.findPointerIndex(pointer)
        if(at<0) return
        velocity?.addMovement(event)
        val raw=dragStart-(event.getX(at)-downX)/step*direction
        val edge=raw.coerceIn(0f,keys.lastIndex.toFloat())
        position=edge+((raw-edge)*.24f).coerceIn(-.24f,.24f)
        updatePositions()
    }
    private fun stopTouch(){ velocity?.recycle(); velocity=null; dragging=false; pointer=MotionEvent.INVALID_POINTER_ID }
    private fun stopAnimation(){ val old=animator; animator=null; old?.cancel() }
    private fun snap(dest:Int,notify:Boolean) {
        if(dest !in keys.indices) return
        stopAnimation()
        fun finish() {
            position=dest.toFloat(); updatePositions()
            if(notify&&dest!=selectedIndex) {
                val accepted=selected(keys[dest])
                if(!accepted) snap(selectedIndex,false)
            }
        }
        if(abs(position-dest)<.012f){ finish(); return }
        val anim=ValueAnimator.ofFloat(position,dest.toFloat()).apply {
            duration=(165+55*abs(position-dest)).roundToInt().coerceAtMost(305).toLong()
            interpolator=if(palette==CamTheme.GLASS) glassSpring else PathInterpolator(.16f,1f,.3f,1f)
            addUpdateListener { position=it.animatedValue as Float; updatePositions() }
            addListener(object:AnimatorListenerAdapter(){
                override fun onAnimationEnd(animation:Animator){ if(animator===animation) { animator=null; finish() } }
            })
        }
        animator=anim; anim.start()
    }
    override fun onInitializeAccessibilityNodeInfo(info:AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className="android.widget.HorizontalScrollView"; info.isScrollable=allowed&&keys.size>1
        if(allowed&&selectedIndex<keys.lastIndex) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if(allowed&&selectedIndex>0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }
    override fun performAccessibilityAction(action:Int,args:Bundle?):Boolean = when {
        allowed&&action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD&&selectedIndex<keys.lastIndex -> {stepBy(1); true}
        allowed&&action==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD&&selectedIndex>0 -> {stepBy(-1); true}
        else->super.performAccessibilityAction(action,args)
    }
    override fun onKeyDown(code:Int,event:KeyEvent):Boolean {
        if(allowed&&code in listOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT)) {
            stepBy(if((code==KeyEvent.KEYCODE_DPAD_LEFT)==(direction>0)) -1 else 1); return true
        }
        return super.onKeyDown(code,event)
    }
    override fun onDetachedFromWindow(){ stopAnimation(); stopTouch(); super.onDetachedFromWindow() }
}
