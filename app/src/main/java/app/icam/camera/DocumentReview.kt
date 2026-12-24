package app.icam.camera

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

internal class DocumentReview(context:Context,onAdd:(FloatArray)->Unit,onRetake:()->Unit):FrameLayout(context) {
    private val palette=context.camTheme
    private val amber=palette.accent
    private val corners=Corners(context)
    private val status=label("Opening camera photo…",14f,palette.muted)
    private val add=button("Add page",true) { onAdd(corners.selection.copyOf()) }
    private val reset=button("Reset corners",false) { corners.reset() }
    private val retake=button("Retake",false,onRetake)
    init {
        background=palette.backdrop(); isClickable=true; isFocusable=true
        addView(LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            addView(LinearLayout(context).apply {
                orientation=LinearLayout.VERTICAL; setPadding(dp(19),dp(12),dp(19),dp(10))
                addView(label("Adjust page",24f,palette.text,true))
                status.accessibilityLiveRegion=ACCESSIBILITY_LIVE_REGION_POLITE
                addView(status)
            },LinearLayout.LayoutParams(-1,-2))
            addView(corners,LinearLayout.LayoutParams(-1,0,1f))
            addView(LinearLayout(context).apply {
                setBackgroundColor(palette.plate); setPadding(dp(16),dp(8),dp(16),dp(12))
                orientation=LinearLayout.VERTICAL
                addView(reset,LinearLayout.LayoutParams(-1,dp(44)).apply { bottomMargin=dp(8) })
                addView(LinearLayout(context).apply {
                    addView(retake,LinearLayout.LayoutParams(0,dp(48),1f).apply { marginEnd=dp(8) })
                    addView(add,LinearLayout.LayoutParams(0,dp(48),1.3f))
                })
            },LinearLayout.LayoutParams(-1,-2))
        },LayoutParams(-1,-1))
        update("Opening camera photo…",false)
    }
    fun setSafePadding(top:Int,bottom:Int) { setPadding(0,top,0,bottom) }
    fun showPage(image:Bitmap) { corners.show(image); update("Drag the four corners onto the edges of the page.",true) }
    fun update(text:String,ready:Boolean,writing:Boolean=false) {
        corners.isEnabled=ready; status.text=context.word(text)
        add.isEnabled=ready; add.alpha=if(ready) 1f else .45f
        reset.isEnabled=ready; reset.alpha=add.alpha
        retake.isEnabled=!writing; retake.alpha=if(writing) .45f else 1f
    }
    private fun label(name:String,size:Float,color:Int,bold:Boolean=false)=TextView(context).apply {
        text=context.word(name); textSize=size; setTextColor(color)
        if(bold) setTypeface(Typeface.DEFAULT,Typeface.BOLD)
    }
    private fun button(name:String,primary:Boolean,click:()->Unit)=label(name,14f,if(primary) (if(palette==CamTheme.WHITE) WHITE else 0xFF16130A.toInt()) else palette.text,true).apply {
        gravity=Gravity.CENTER
        background=GradientDrawable().apply { setColor(if(primary) amber else palette.plate); cornerRadius=dp(13).toFloat() }
        setOnClickListener { click() }; isFocusable=true
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).roundToInt()

    private class Corners(context:Context):View(context) {
        var selection=DocumentScan.initialCorners(); private set
        private var photo:Bitmap?=null
        private val box=RectF()
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val outline=Path()
        private var active=-1
        private var dragX=0f
        private var dragY=0f
        private val density=resources.displayMetrics.density
        private val tint=0xFFFFD56C.toInt()
        init { contentDescription=context.word("Page boundary. Drag all four handles onto the page corners."); isFocusable=true }
        fun show(image:Bitmap) { photo=image; invalidate() }
        fun reset() { selection=DocumentScan.initialCorners(); invalidate(); announceForAccessibility(context.word("Corners reset")) }
        override fun onInitializeAccessibilityNodeInfo(node:AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(node)
            node.className=View::class.java.name
        }
        override fun onDraw(canvas:Canvas) {
            val bitmap=photo ?: return
            val inset=19*density
            val ratio=min((width-2*inset).coerceAtLeast(1f)/bitmap.width,(height-2*inset).coerceAtLeast(1f)/bitmap.height)
            val w=bitmap.width*ratio; val h=bitmap.height*ratio
            box.set((width-w)/2,(height-h)/2,(width+w)/2,(height+h)/2)
            pen.style=Paint.Style.FILL; pen.color=Color.WHITE
            canvas.drawBitmap(bitmap,null,box,pen)
            outline.rewind(); outline.moveTo(x(0),y(0))
            for(i in 1..3) outline.lineTo(x(i),y(i))
            outline.close()
            canvas.save(); canvas.clipRect(box); canvas.clipOutPath(outline); canvas.drawColor(0x84000000.toInt()); canvas.restore()
            pen.style=Paint.Style.STROKE;pen.strokeWidth=2*density; pen.color=tint; canvas.drawPath(outline,pen)
            pen.style=Paint.Style.FILL
            for(i in 0..3) {
                pen.color=0xFF16120A.toInt(); canvas.drawCircle(x(i),y(i),13*density,pen)
                pen.color=tint; canvas.drawCircle(x(i),y(i),if(i==active) 11*density else 8.5f*density,pen)
            }
        }
        private fun x(i:Int)=box.left+selection[i*2]*box.width()
        private fun y(i:Int)=box.top+selection[i*2+1]*box.height()
        override fun onTouchEvent(event:MotionEvent):Boolean {
            if(!isEnabled||photo==null||box.width()<1||box.height()<1) return false
            val px=event.x; val py=event.y
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    active=(0..3).minByOrNull { hypot(x(it)-px,y(it)-py) } ?: return false
                    if(hypot(x(active)-px,y(active)-py)>54*density) { active=-1; return false }
                    dragX=x(active)-px; dragY=y(active)-py; invalidate(); return true
                }
                MotionEvent.ACTION_MOVE -> if(active>=0) {
                    val test=selection.copyOf()
                    test[2*active]=((px+dragX-box.left)/box.width()).coerceIn(0f,1f)
                    test[2*active+1]=((py+dragY-box.top)/box.height()).coerceIn(0f,1f)
                    if(DocumentScan.valid(test)) { selection=test; invalidate() }
                    return true
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> { active=-1; invalidate(); return true }
            }
            return active>=0
        }
    }
}
