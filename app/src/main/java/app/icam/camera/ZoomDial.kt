package app.icam.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.RectF
import android.view.View
import kotlin.math.*

internal class ZoomDial(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    var dockValueToStrip = false
        set(value) { if(field!=value) { field=value; invalidate() } }

    companion object { const val STRIP_HEIGHT_DP=28 }

    private var glassEdge:Shader?=null
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        if(context.camTheme==CamTheme.GLASS && w>0 && h>0) {
            glassEdge=LinearGradient(0f,0f,w.toFloat(),h.toFloat(),intArrayOf(0xC3D8E2EF.toInt(),0x82495566.toInt(),0xBE191923.toInt()),null,Shader.TileMode.CLAMP)
        }
    }
    private var value = 1f
    private var low = 1f
    private var high = 1f
    private var marks = emptyList<Float>()
    private var angles=FloatArray(0)
    private var degreesPerLog=0f
    private var text = "1×"

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }

    fun drawZoom(value: Float, low: Float, high: Float, marks: List<Float>, text: String) {
        this.value = value
        if(this.low!=low || this.high!=high || this.marks!=marks) {
            this.low=low; this.high=high; this.marks=marks
            val span=ln(high/low)
            degreesPerLog=if(span>.001f) 141f/span else 0f
            angles=FloatArray(marks.size) { ln(marks[it]/low)*degreesPerLog }
        }
        this.text = text
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val radius = width * .61f
        val cy = radius + context.dp(2)
        val displayRadius = radius - context.dp(11)
        val stripTop=height-context.dp(STRIP_HEIGHT_DP).toFloat()
        if(dockValueToStrip) { canvas.save(); canvas.clipRect(0f,0f,width.toFloat(),stripTop) }
        paint.color = 0xBD201E1B.toInt()
        paint.shader=glassEdge
        canvas.drawCircle(cx,cy,radius,paint)
        paint.shader=null
        if(glassEdge!=null) {
            paint.style=Paint.Style.STROKE; paint.strokeWidth=context.dp(1).toFloat(); paint.color=0x8AF6FAFF.toInt()
            canvas.drawCircle(cx,cy,radius-context.dp(1),paint)
            paint.style=Paint.Style.FILL
        }
        if(degreesPerLog==0f) { if(dockValueToStrip) canvas.restore(); return }
        val centerAngle=ln(value/low)*degreesPerLog
        fun ticks(deg: Float, major: Boolean) {
            val a = Math.toRadians(deg.toDouble())
            val dx = sin(a).toFloat(); val dy = -cos(a).toFloat()
            val inner = displayRadius - context.dp(if (major) 10 else 6)
            paint.color = if (major) 0xE6FFFFFF.toInt() else 0x57FFFFFF
            paint.strokeWidth = context.dp(if (major) 2 else 1).toFloat()
            canvas.drawLine(cx + dx * displayRadius, cy + dy * displayRadius, cx + dx * inner, cy + dy * inner, paint)
        }
        for (i in 0..56) {
            val angle=141f*i/56f
            val deg=angle-centerAngle
            if(abs(deg) in 1.8f..58f && angles.none { abs(it-angle)<1.45f }) ticks(deg,false)
        }
        paint.textAlign = Paint.Align.CENTER
        val font = resources.displayMetrics.scaledDensity
        for(i in marks.indices) {
            val ratio=marks[i]
            val deg=angles[i]-centerAngle
            if (abs(deg) !in 11f..54f) continue
            ticks(deg, true)
            val a = Math.toRadians(deg.toDouble())
            val labelR = displayRadius - context.dp(27)
            val labelX = cx + sin(a).toFloat() * labelR
            val labelY = cy - cos(a).toFloat() * labelR
            paint.color = Color.WHITE; paint.textSize = 13f * font
            canvas.save()
            canvas.rotate(deg * .64f, labelX, labelY)
            canvas.drawText(ratioLabel(ratio).removeSuffix("×"), labelX, labelY, paint)
            canvas.restore()
        }
        val indicatorY = cy - displayRadius - context.dp(2)
        paint.color = GOLD
        bounds.set(cx - context.dp(2), indicatorY, cx + context.dp(2), indicatorY + context.dp(13))
        canvas.drawRoundRect(bounds, 2f, 2f, paint)
        if(dockValueToStrip) {
            canvas.restore()
            // Draw a continuous strip at the wheel's base without a second translucent layer.
            paint.color=0xBD201E1B.toInt(); paint.shader=glassEdge
            canvas.drawRect(0f,stripTop,width.toFloat(),height.toFloat(),paint)
            paint.shader=null
        }
        paint.color=GOLD
        paint.textSize = 19f * font; paint.isFakeBoldText = true
        if(dockValueToStrip) {
            paint.textSize=min(paint.textSize,context.dp(24).toFloat())
            canvas.drawText(text,cx,(stripTop+height)/2-(paint.ascent()+paint.descent())/2f,paint)
        } else canvas.drawText(text,cx,indicatorY+context.dp(38),paint)
        paint.isFakeBoldText = false
    }
}

internal fun ratioLabel(value: Float): String =
    if (abs(value - value.roundToInt()) < .045f) "${value.roundToInt()}×"
    else String.format(java.util.Locale.US, "%.1f×", value)

/** Leftward touch travel increases the camera ratio, as it moves the scale under the fixed mark. */
internal fun dialRatio(start:Float, dx:Float, minimum:Float, maximum:Float, travel:Float):Float {
    val span=ln(maximum/minimum)
    return exp(ln(start.coerceIn(minimum,maximum))-dx/travel*span).coerceIn(minimum,maximum)
}

/** Label supported integers on the dial, without creating lens presets or haptics. */
internal fun wholeZoomMarks(low:Float,high:Float,major:List<Float>):List<Float> {
    val whole=(1..10).map(Int::toFloat).filter { it in low..high }
    return (major.filter { bound -> whole.none { abs(it-bound)<.075f } }+whole).distinct().sorted()
}
