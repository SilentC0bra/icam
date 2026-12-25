package app.icam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Both images share one normalized center and zoom, including when switching at high magnification. */
internal class BurstCompareView(context:Context,private val images:List<Bitmap>,private val indices:List<Int>,private val close:()->Unit):FrameLayout(context) {
    private val colors=context.camTheme
    private var index=0
    private val stage=Viewport(context)
    private val buttons=ArrayList<TextView>()
    init {
        require(images.size==2 && indices.size==2)
        background=colors.backdrop(); isClickable=true; isFocusable=true
        val col=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; setPadding(context.dp(14),context.dp(22),context.dp(14),context.dp(20)) }
        addView(col,LayoutParams(-1,-1))
        col.addView(context.label("Compare burst photos",19f),LinearLayout.LayoutParams(-1,context.dp(44)))
        col.addView(context.label("Pinch to zoom, drag to move. Both photos use the same view.",13f,colors.muted).apply { maxLines=3 },LinearLayout.LayoutParams(-1,context.dp(52)))
        col.addView(stage,LinearLayout.LayoutParams(-1,0,1f))
        val row=LinearLayout(context).apply { gravity=Gravity.CENTER; setPadding(0,context.dp(10),0,context.dp(6)) }
        col.addView(row,LinearLayout.LayoutParams(-1,context.dp(65)))
        indices.forEachIndexed { i,n ->
            val b=context.label(context.word("Photo %d",n),15f).apply { setOnClickListener { display(i) } }
            buttons.add(b)
            row.addView(b,LinearLayout.LayoutParams(0,context.dp(44),1f).apply { marginStart=context.dp(5); marginEnd=context.dp(5) })
        }
        val bottom=LinearLayout(context).apply { gravity=Gravity.CENTER }
        col.addView(bottom,LinearLayout.LayoutParams(-1,context.dp(48)))
        for((title,click) in listOf<Pair<String,()->Unit>>("Reset zoom" to { stage.reset() },"Done" to close)) {
            bottom.addView(context.label(title,14f).apply { background=colors.surface(context,20); setOnClickListener { click() } },
                LinearLayout.LayoutParams(0,context.dp(42),1f).apply { marginStart=context.dp(5); marginEnd=context.dp(5) })
        }
        display(0)
    }
    private fun display(i:Int) {
        index=i; stage.contentDescription=context.word("Photo %d",indices[i]); stage.invalidate()
        buttons.forEachIndexed { j,b -> b.isSelected=i==j; b.setTextColor(if(i==j) colors.accent else colors.text); b.background=colors.surface(context,20,i==j) }
    }
    private inner class Viewport(context:Context):View(context) {
        private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
        private var zoom=1f; private var centerX=.5f; private var centerY=.5f
        private var x=0f; private var y=0f; private var pointer=MotionEvent.INVALID_POINTER_ID
        private val detector=ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d:ScaleGestureDetector):Boolean {
                val (w,h)=dimensions(); val from=zoom
                zoom=(zoom*d.scaleFactor).coerceIn(1f,6f)
                centerX+=(d.focusX-width/2f)*(1f/from-1f/zoom)/w
                centerY+=(d.focusY-height/2f)*(1f/from-1f/zoom)/h
                clamp(); invalidate(); return true
            }
        })
        private fun dimensions():Pair<Float,Float> {
            val image=images[index]
            val scale=min(width.coerceAtLeast(1)/image.width.toFloat(),height.coerceAtLeast(1)/image.height.toFloat())
            return image.width*scale to image.height*scale
        }
        private fun clamp() {
            val (w,h)=dimensions()
            val mx=min(.5f,width/(2f*w*zoom)); val my=min(.5f,height/(2f*h*zoom))
            centerX=centerX.coerceIn(mx,1f-mx); centerY=centerY.coerceIn(my,1f-my)
        }
        fun reset() { zoom=1f; centerX=.5f; centerY=.5f; invalidate() }
        override fun onDraw(c:Canvas) {
            c.drawColor(0xFF08080B.toInt()); val (w,h)=dimensions()
            val left=width/2f-centerX*w*zoom; val top=height/2f-centerY*h*zoom
            c.drawBitmap(images[index],null,RectF(left,top,left+w*zoom,top+h*zoom),paint)
        }
        override fun onTouchEvent(event:MotionEvent):Boolean {
            detector.onTouchEvent(event)
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pointer=event.getPointerId(0); x=event.x; y=event.y }
                MotionEvent.ACTION_MOVE -> {
                    val i=event.findPointerIndex(pointer)
                    if(i>=0) {
                        val x1=event.getX(i); val y1=event.getY(i)
                        if(!detector.isInProgress && event.pointerCount==1) {
                            val (w,h)=dimensions();centerX-=(x1-x)/(w*zoom); centerY-=(y1-y)/(h*zoom); clamp(); invalidate()
                        }
                        x=x1; y=y1
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> if(event.getPointerId(event.actionIndex)==pointer) {
                    val i=if(event.actionIndex==0) 1 else 0; pointer=event.getPointerId(i); x=event.getX(i); y=event.getY(i)
                }
                MotionEvent.ACTION_UP -> { pointer=MotionEvent.INVALID_POINTER_ID; performClick() }
                MotionEvent.ACTION_CANCEL -> pointer=MotionEvent.INVALID_POINTER_ID
            }
            return true
        }
        override fun performClick():Boolean = super.performClick()
    }
}
