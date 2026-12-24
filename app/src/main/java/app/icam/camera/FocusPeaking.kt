package app.icam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import androidx.camera.view.PreviewView
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

/** Analyze preview pixels only, never the saved image or the overlays above the viewfinder. */
internal class FocusPeaking(context:Context, private val preview:PreviewView):View(context) {
    private val worker=Executors.newSingleThreadExecutor()
    private val paint=Paint().apply { isFilterBitmap=false }
    private var edgeBitmap:Bitmap?=null
    private var running=false
    private var closed=false
    private var generation=0
    private val frame=Runnable { analyze() }
    init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO; visibility=INVISIBLE }
    fun watch(active:Boolean) {
        if(running==active || closed) return
        running=active; generation++; removeCallbacks(frame)
        visibility=if(active) VISIBLE else INVISIBLE
        if(active) post(frame) else { edgeBitmap=null; invalidate() }
    }
    private fun analyze() {
        if(!running || closed) return
        val bitmap=runCatching { preview.bitmap }.getOrNull()
        if(bitmap==null || bitmap.width<4 || bitmap.height<4) { bitmap?.recycle(); postDelayed(frame,200); return }
        val token=generation
        worker.execute {
            var thumb:Bitmap?=null
            val rendered=runCatching {
                val long=max(bitmap.width,bitmap.height)
                val w=(bitmap.width*252/long).coerceAtLeast(4)
                val h=(bitmap.height*252/long).coerceAtLeast(4)
                val scaled=Bitmap.createScaledBitmap(bitmap,w,h,true).also { thumb=it }
                val rgb=IntArray(w*h); scaled.getPixels(rgb,0,w,0,0,w,h)
                Bitmap.createBitmap(edgePixels(rgb,w,h),w,h,Bitmap.Config.ARGB_8888)
            }.getOrNull()
            if(thumb!==bitmap) thumb?.recycle()
            bitmap.recycle()
            post {
                if(token==generation && running && !closed) { edgeBitmap=rendered; invalidate(); postDelayed(frame,155) }
                else rendered?.recycle()
            }
        }
    }
    override fun onDraw(canvas:Canvas) { edgeBitmap?.let { canvas.drawBitmap(it,null,Rect(0,0,width,height),paint) } }
    fun close() { watch(false); closed=true; worker.shutdown() }
    companion object {
        fun edgePixels(pixels:IntArray,w:Int,h:Int):IntArray {
            val luma=pixels.map { ((it shr 16 and 255)*77+(it shr 8 and 255)*150+(it and 255)*29) shr 8 }.toIntArray()
            val result=IntArray(w*h)
            for(y in 1 until h-1) for(x in 1 until w-1) {
                val i=y*w+x
                val gx=luma[i-w+1]+2*luma[i+1]+luma[i+w+1]-luma[i-w-1]-2*luma[i-1]-luma[i+w-1]
                val gy=luma[i+w-1]+2*luma[i+w]+luma[i+w+1]-luma[i-w-1]-2*luma[i-w]-luma[i-w+1]
                val edge=abs(gx)+abs(gy)
                if(edge>225) result[i]=((110+(edge-225)/4).coerceAtMost(220) shl 24) or 0x53FF88
            }
            return result
        }
    }
}
