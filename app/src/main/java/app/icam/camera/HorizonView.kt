package app.icam.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

internal class HorizonView(context:Context) : View(context),SensorEventListener {
    private val sensors=context.getSystemService(SensorManager::class.java)
    private val source=sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val supported:Boolean get()=source!=null
    private var active=false
    private var settled=false
    private var gx=0f
    private var gy=0f
    private var gz=0f
    private var angle:Float?=null
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND }
    init { visibility=GONE; importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun watch(show:Boolean) {
        if(show==active) return
        if(show&&source!=null) {
            active=sensors?.registerListener(this,source,SensorManager.SENSOR_DELAY_GAME)==true
            visibility=if(active) VISIBLE else GONE
        } else {
            sensors?.unregisterListener(this); active=false; settled=false; angle=null; visibility=GONE
        }
    }
    override fun onAccuracyChanged(sensor:Sensor?,accuracy:Int)=Unit
    override fun onSensorChanged(event:SensorEvent) {
        if(!active) return
        val blend=if(!settled || event.sensor.type==Sensor.TYPE_GRAVITY) 1f else .17f
        val x=event.values[0]; val y=event.values[1]; val z=event.values[2]
        if(!x.isFinite()||!y.isFinite()||!z.isFinite()) return
        gx+=(x-gx)*blend; gy+=(y-gy)*blend; gz+=(z-gz)*blend; settled=true
        angle=roll(gx,gy,gz)
        postInvalidateOnAnimation()
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        val roll=angle ?: return
        val unit=resources.displayMetrics.density
        val middleX=width*.5f; val middleY=height*.57f
        val good=abs(roll)<=1.4f
        val tint=if(good) 0xFFFFD56C.toInt() else Color.WHITE
        fun line(x1:Float,x2:Float) {
            pen.color=0x99000000.toInt(); pen.strokeWidth=5*unit
            canvas.drawLine(x1,middleY,x2,middleY,pen)
            pen.color=tint; pen.strokeWidth=2*unit
            canvas.drawLine(x1,middleY,x2,middleY,pen)
        }
        line(middleX-61*unit,middleX-43*unit); line(middleX+43*unit,middleX+61*unit)
        canvas.save(); canvas.rotate(-roll,middleX,middleY)
        line(middleX-37*unit,middleX+37*unit); canvas.restore()
    }
    companion object {
        /** A sharp change of device orientation wraps to the next 90° reference. */
        @JvmStatic internal fun roll(x:Float,y:Float,z:Float):Float? {
            if(hypot(x,y)<3.2f || abs(z)>9f) return null // Too flat to infer roll about the lens axis.
            val a=Math.toDegrees(atan2(x,y).toDouble()).toFloat()
            return ((a+225f)%90f)-45f
        }
    }
}
