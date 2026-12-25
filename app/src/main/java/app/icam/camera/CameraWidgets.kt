package app.icam.camera

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.TextView
import kotlin.math.*

internal const val GOLD = 0xFFFFDB59.toInt()
internal const val GLASS = 0xA9232321.toInt()
internal const val WHITE = 0xFFF6F6F4.toInt()
internal fun Context.dp(n: Number) = (n.toFloat() * resources.displayMetrics.density + 0.5f).toInt()
internal fun pill(fill: Int, radius: Float, border: Int = 0) = GradientDrawable().apply {
    setColor(fill); cornerRadius = radius
    if (border != 0) setStroke(1, border)
}
internal fun Context.label(text: String, size: Float = 13f, color: Int = camTheme.text) = TextView(this).apply {
    this.text = word(text); textSize = size; setTextColor(color); gravity = Gravity.CENTER
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    includeFontPadding = false
}

internal class Glyph(context: Context, private val form: String, desc: String, val plate: Boolean = true) : View(context) {
    var tint = context.camTheme.text; set(value) { field = value; invalidate() }
    var crossed = false; set(value) { field = value; invalidate() }
    var video = false; set(value) { field = value; invalidate() }
    var recording = false; set(value) { field = value; invalidate() }
    private var backgroundPlate:GradientDrawable?=null
    var livePlate:GlassPlate?=null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    init { contentDescription = context.word(desc); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
    override fun getAccessibilityClassName() = "android.widget.Button"
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f; val cy = height / 2f; val radius = min(cx, cy) - 2f
        fun solid(c: Int) { p.style = Paint.Style.FILL; p.color = c }
        fun line(c: Int, w: Float) { p.style = Paint.Style.STROKE; p.color = c; p.strokeWidth = w }
        if (form == "shutter") {
            line(if (isEnabled) tint else 0xFF8B8B88.toInt(), radius * .077f)
            canvas.drawCircle(cx, cy, radius * .939f, p)
            solid(if (!isEnabled) 0xFF90908D.toInt() else if (video) 0xFFFF443B.toInt() else tint)
            if (recording) {
                val r = radius * .42f
                canvas.drawRoundRect(cx-r, cy-r, cx+r, cy+r, r*.27f, r*.27f,p)
            } else canvas.drawCircle(cx, cy, radius * .79f, p)
            return
        }
        if (plate) {
            val r=min(radius,context.dp(24).toFloat()).roundToInt()
            (livePlate ?: backgroundPlate ?: context.camTheme.surface(context,50).also { backgroundPlate=it }).apply {
                alpha=if(isPressed) 180 else 255
                setBounds((cx-r).toInt(),(cy-r).toInt(),(cx+r).toInt(),(cy+r).toInt()); draw(canvas)
            }
        }
        canvas.save()
        val glyphSize = min(min(width, height) * .54f, context.dp(26).toFloat())
        canvas.translate(cx,cy); canvas.scale(glyphSize / 24f,glyphSize / 24f)
        val active = if(isEnabled) tint else 0xFF999996.toInt()
        line(active, 1.65f)
        fun path(vararg v: Float, close: Boolean = false): Path = Path().apply {
            moveTo(v[0],v[1]); for (i in 2 until v.size step 2) lineTo(v[i],v[i+1]); if (close) close()
        }
        when (form) {
            "gear" -> {
                canvas.drawCircle(0f,0f,6.9f,p); canvas.drawCircle(0f,0f,2.65f,p)
                for(i in 0..7) { val angle=i*PI.toFloat()/4f; canvas.drawLine(7f*cos(angle),7f*sin(angle),10f*cos(angle),10f*sin(angle),p) }
            }
            "dots" -> { solid(active); for(x in listOf(-5f,0f,5f)) for(y in listOf(-2.6f,2.6f)) canvas.drawCircle(x,y,1.55f,p) }
            "flip" -> {
                canvas.drawArc(-8f,-8f,8f,8f,197f,147f,false,p)
                canvas.drawArc(-8f,-8f,8f,8f,17f,147f,false,p)
                canvas.drawPath(path(8.5f,-6.5f,7.6f,-1.8f,3.2f,-3.1f),p)
                canvas.drawPath(path(-8.5f,6.5f,-7.6f,1.8f,-3.2f,3.1f),p)
            }
            "flash" -> {
                solid(active); canvas.drawPath(path(3.8f,-11f,-6.4f,1.6f,-.6f,1.6f,-3.5f,11f,7f,-2.2f,1.1f,-2.2f,close=true),p)
                if(crossed) { line(0xFF343433.toInt(),3.3f); canvas.drawLine(-8f,-8f,8f,8f,p); line(active,1.25f); canvas.drawLine(-8f,-8f,8f,8f,p) }
            }
            "exposure" -> { canvas.drawLine(-6f,-5f,6f,-5f,p); canvas.drawLine(0f,-10f,0f,0f,p); canvas.drawLine(-6f,5f,6f,5f,p) }
            "timer" -> { canvas.drawArc(-8f,-8f,8f,8f,-96f,317f,false,p); canvas.drawPath(path(-1f,-5f,0f,-1f,3f,0f),p); canvas.drawLine(-2f,-10f,2f,-10f,p) }
            "grid" -> { canvas.drawRoundRect(-8f,-8f,8f,8f,2f,2f,p); for (i in listOf(-2.6f,2.6f)) { canvas.drawLine(-8f,i,8f,i,p); canvas.drawLine(i,-8f,i,8f,p) } }
            "ratio" -> { for(x in listOf(-1f,1f)) for(y in listOf(-1f,1f)) canvas.drawPath(path(x*4f,y*8f,x*8f,y*8f,x*8f,y*4f),p) }
            "styles" -> { solid(active); for(x in -2..2) for(y in -2..2) if(abs(x)+abs(y)<4) canvas.drawCircle(x*3.75f,y*3.75f,if(x==0&&y==0) 1.6f else .85f,p) }
            "photo" -> {
                canvas.drawRoundRect(-8f,-7f,8f,7f,2f,2f,p); canvas.drawCircle(-3f,-2.6f,1.25f,p)
                canvas.drawPath(path(-7f,5f,-2f,.2f,1f,2.5f,4.5f,-.9f,8f,2.4f),p)
            }
            "depth" -> { solid(active); p.typeface=Typeface.create("serif",Typeface.ITALIC); p.textSize=22f; p.textAlign=Paint.Align.CENTER; canvas.drawText("ƒ",0f,7f,p) }
            "focus" -> { canvas.drawRoundRect(-7f,-7f,7f,7f,2f,2f,p); canvas.drawCircle(0f,0f,2.5f,p) }
            "close" -> { canvas.drawLine(-5f,-5f,5f,5f,p); canvas.drawLine(-5f,5f,5f,-5f,p) }
            "sound" -> { canvas.drawRoundRect(-3f,-8f,3f,2f,3f,3f,p); canvas.drawArc(-6f,-5f,6f,6f,0f,180f,false,p); canvas.drawLine(0f,6f,0f,9f,p) }
            "arrow" -> canvas.drawPath(path(2f,-6f,-4f,0f,2f,6f),p)
            "check" -> canvas.drawPath(path(-5f,0f,-1f,4f,6f,-4f),p)
        }
        canvas.restore()
    }
}

internal class FramingOverlay(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var grid = false; set(value) { field = value; invalidate() }
    private var fx = -100f; private var fy = -100f
    private var locked = false
    private var adjust = false
    private val dismiss = Runnable { fx = -100f; invalidate() }
    private fun radius()=context.dp(35).toFloat()
    private fun sunX():Float = if(fx+radius()+context.dp(26)>width) fx-radius()-context.dp(15) else fx+radius()+context.dp(15)
    fun isExposureTarget(x:Float,y:Float):Boolean = fx>=0f && abs(x-sunX())<context.dp(20) && abs(y-fy)<context.dp(42)
    fun holdVisible() { removeCallbacks(dismiss); if(!locked) postDelayed(dismiss,3200) }
    fun clear(){ removeCallbacks(dismiss); fx=-100f; locked=false; invalidate() }
    fun focus(x:Float, y:Float, hold:Boolean=false, exposure:Boolean=false) {
        val r=radius(); fx=x.coerceIn(r,width.toFloat().coerceAtLeast(2*r)-r); fy=y.coerceIn(r,height.toFloat().coerceAtLeast(2*r)-r)
        adjust=exposure; locked=hold; holdVisible(); invalidate()
    }
    override fun onDraw(c:Canvas) {
        if(grid) {
            paint.color = 0x60FFFFFF; paint.strokeWidth = resources.displayMetrics.density
            for(i in 1..2) { val x=width*i/3f; val y=height*i/3f; c.drawLine(x,0f,x,height.toFloat(),paint); c.drawLine(0f,y,width.toFloat(),y,paint) }
        }
        if(fx<0) return
        val r=radius()
        paint.color=GOLD; paint.style=Paint.Style.STROKE; paint.strokeWidth=context.dp(1).toFloat()
        c.drawRoundRect(fx-r,fy-r,fx+r,fy+r,3f,3f,paint)
        if(adjust) {
            val u=context.dp(1).toFloat(); val x=sunX()
            c.drawCircle(x,fy,3.0f*u,paint)
            for(i in 0..7){ val t=2*PI*i/8; val xx=cos(t).toFloat(); val yy=sin(t).toFloat(); c.drawLine(x+4.6f*u*xx,fy+4.6f*u*yy,x+6.3f*u*xx,fy+6.3f*u*yy,paint) }
        }
        paint.style=Paint.Style.FILL
        if(locked) {
            paint.textSize=context.dp(10).toFloat(); paint.typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            paint.textAlign=Paint.Align.CENTER; c.drawText("AE/AF LOCK",fx,max(context.dp(10).toFloat(),fy-r-context.dp(7)),paint)
        }
    }
}

internal class CircleThumbnail(context:Context):android.widget.ImageView(context) {
    private val clip=Path()
    override fun onSizeChanged(w:Int,h:Int,oldW:Int,oldH:Int){
        super.onSizeChanged(w,h,oldW,oldH); clip.rewind(); clip.addCircle(w/2f,h/2f,min(w,h)/2f,Path.Direction.CW)
    }
    override fun onDraw(canvas:Canvas){
        canvas.save(); canvas.clipPath(clip); super.onDraw(canvas); canvas.restore()
    }
}
