package app.icam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.widget.LinearLayout
import androidx.camera.view.PreviewView

/** A small in-memory snapshot provides a soft camera backdrop when the glass controls open. */
internal class FrostedControls(context:Context):LinearLayout(context) {
    private val palette=context.camTheme
    private val fill=palette.surface(context,34)
    private val clip=Path()
    private val bounds=RectF()
    private val bitmapBounds=RectF()
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private var snapshot:Bitmap?=null
    private var source:PreviewView?=null
    init { setWillNotDraw(false) }
    fun freezeFrom(preview:PreviewView) {
        if(palette!=CamTheme.GLASS) return
        source=preview
        val captured=runCatching { preview.bitmap }.getOrNull()
        snapshot=captured?.let { image ->
            Bitmap.createScaledBitmap(image,24,(24f*image.height/image.width).toInt().coerceIn(10,45),true)
        }
        invalidate()
    }
    fun clearFrost() { snapshot=null; source=null; invalidate() }
    override fun onDraw(canvas:Canvas) {
        if(palette==CamTheme.GLASS && width>0 && height>0) {
            val point=source
            val image=snapshot
            if(point!=null && image!=null) {
                val radius=context.dp(34).toFloat()
                bounds.set(0f,0f,width.toFloat(),height.toFloat()); clip.rewind(); clip.addRoundRect(bounds,radius,radius,Path.Direction.CW)
                bitmapBounds.set((point.left-left).toFloat(),(point.top-top).toFloat(),(point.right-left).toFloat(),(point.bottom-top).toFloat())
                val save=canvas.save(); canvas.clipPath(clip); canvas.drawBitmap(image,null,bitmapBounds,paint); canvas.restoreToCount(save)
            }
            fill.setBounds(0,0,width,height); fill.draw(canvas)
        }
        super.onDraw(canvas)
    }
    override fun onDetachedFromWindow() { clearFrost(); super.onDetachedFromWindow() }
}
