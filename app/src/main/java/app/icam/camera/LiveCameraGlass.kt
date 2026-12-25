package app.icam.camera

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import android.view.animation.Interpolator
import androidx.camera.view.PreviewView
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt

/** One tiny, throttled camera sample for all glass surfaces, never a full-screen readback. */
internal class LiveCameraGlass(private val preview:PreviewView, private val canSample:()->Boolean) {
    private val plates=mutableListOf<GlassPlate>()
    private val matrix=Matrix()
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private var input:Bitmap?=null
    private var samples=arrayOfNulls<Bitmap>(2)
    private var sampleIndex=0
    private val canvas=Canvas()
    private var running=false
    var frame:Bitmap?=null
        private set
    private val ticker=object:Runnable {
        override fun run() {
            if(!running) return
            val start=SystemClock.uptimeMillis()
            if(preview.isShown && preview.hasWindowFocus() && canSample() &&
                preview.previewStreamState.value==PreviewView.StreamState.STREAMING && plates.any { it.shown() }) sample()
            if(running) preview.postDelayed(this,if(SystemClock.uptimeMillis()-start>5) 300L else 100L)
        }
    }

    fun plate(view:View, radius:Float):GlassPlate = GlassPlate(this,preview,view,radius).also { plates.add(it) }
    fun start() { if(!running) { running=true; preview.post(ticker) } }
    fun stop() {
        running=false; preview.removeCallbacks(ticker)
        frame=null; input=null; samples=arrayOfNulls(2); canvas.setBitmap(null)
        plates.forEach { it.reset() }
    }

    /** PreviewView puts the orientation in the texture and the crop in the child View matrix. */
    private fun sample() {
        val texture=preview.getChildAt(0) as? TextureView ?: return
        val vw=preview.width; val vh=preview.height
        val tw=texture.width; val th=texture.height
        if(!texture.isAvailable || minOf(vw,vh,tw,th)<2) return
        val iw=(80f*tw/maxOf(tw,th)).roundToInt().coerceAtLeast(2)
        val ih=(80f*th/maxOf(tw,th)).roundToInt().coerceAtLeast(2)
        val raw=input?.takeIf { it.width==iw && it.height==ih }
            ?: Bitmap.createBitmap(iw,ih,Bitmap.Config.ARGB_8888).also { input=it }
        // Capture includes TextureView's buffer transform. Apply the child's crop separately.
        if(runCatching { texture.getBitmap(raw) }.getOrNull()==null) return
        val fw=(48f*vw/maxOf(vw,vh)).roundToInt().coerceAtLeast(2)
        val fh=(48f*vh/maxOf(vw,vh)).roundToInt().coerceAtLeast(2)
        val next=1-sampleIndex
        val result=samples[next]?.takeIf { it.width==fw && it.height==fh }
            ?: Bitmap.createBitmap(fw,fh,Bitmap.Config.ARGB_8888).also { samples[next]=it }
        matrix.setScale(tw/iw.toFloat(),th/ih.toFloat())
        matrix.postConcat(texture.matrix)
        matrix.postTranslate(texture.left.toFloat(),texture.top.toFloat())
        matrix.postScale(fw/vw.toFloat(),fh/vh.toFloat())
        canvas.setBitmap(result)
        canvas.drawColor(0xFF181B23.toInt(), PorterDuff.Mode.SRC)
        // Five bilinear samples approximate a small blur kernel, at most 2,304 pixels per pass.
        canvas.drawBitmap(raw,matrix,paint)
        paint.alpha=64
        matrix.postTranslate(-1f,0f); canvas.drawBitmap(raw,matrix,paint)
        matrix.postTranslate(2f,0f); canvas.drawBitmap(raw,matrix,paint)
        matrix.postTranslate(-1f,-1f); canvas.drawBitmap(raw,matrix,paint)
        matrix.postTranslate(0f,2f); canvas.drawBitmap(raw,matrix,paint)
        paint.alpha=255
        canvas.setBitmap(null)
        sampleIndex=next; frame=result
        plates.forEach { if(it.shown()) it.refresh() }
    }
}

/** Camera pixels are clipped to a single tinted plate, with the same hairline on every control. */
internal class GlassPlate(
    private val glass:LiveCameraGlass, private val preview:PreviewView,
    private val owner:View, private val radius:Float,
):android.graphics.drawable.Drawable() {
    private val boundsF=RectF()
    private val rim=RectF()
    private val matrix=Matrix()
    private val backdrop=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style=Paint.Style.STROKE
        strokeWidth=(.78f*owner.resources.displayMetrics.density).coerceAtLeast(1f)
    }
    private val bitmaps=arrayOfNulls<Bitmap>(2)
    private val shaders=arrayOfNulls<BitmapShader>(2)
    private var shaderIndex=0
    private var opacity=255
    internal fun shown()=owner.isShown && owner.alpha>.01f && owner.width>0 && owner.height>0
    internal fun refresh() { owner.invalidate() }
    internal fun reset() {
        backdrop.shader=null; bitmaps.fill(null); shaders.fill(null); refresh()
    }
    override fun onBoundsChange(bounds:android.graphics.Rect) {
        boundsF.set(bounds); rim.set(boundsF); rim.inset(edge.strokeWidth/2,edge.strokeWidth/2)
        if(bounds.isEmpty) return
        // Two reflections, strongest at the top/left and softer at the lower edge.
        edge.shader=LinearGradient(boundsF.left,boundsF.top,boundsF.right,boundsF.bottom,
            intArrayOf(0xCBF4F9FF.toInt(),0x4AB6C2D7,0x31465472,0x88D6E4FC.toInt()),
            floatArrayOf(0f,.34f,.71f,1f),Shader.TileMode.CLAMP)
        tint.shader=LinearGradient(boundsF.left,boundsF.top,boundsF.right,boundsF.bottom,
            intArrayOf(0x735B6677,0x80252834.toInt(),0xBF10131B.toInt()),null,Shader.TileMode.CLAMP)
    }
    override fun draw(canvas:Canvas) {
        if(boundsF.isEmpty) return
        val round=min(radius,boundsF.height()/2)
        val bitmap=glass.frame
        backdrop.alpha=opacity
        if(bitmap!=null && preview.width>0 && preview.height>0) {
            val slot=bitmaps.indexOfFirst { it===bitmap }.takeIf { it>=0 } ?: shaderIndex.also {
                shaderIndex=1-shaderIndex; bitmaps[it]=bitmap
                shaders[it]=BitmapShader(bitmap,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
            }
            val shader=checkNotNull(shaders[slot])
            matrix.setScale(preview.width/bitmap.width.toFloat(),preview.height/bitmap.height.toFloat())
            // These controls and the preview are siblings. Clamp to the nearest camera edge in the rails.
            matrix.postTranslate(preview.x-owner.x,preview.y-owner.y)
            shader.setLocalMatrix(matrix); backdrop.shader=shader
        } else {
            backdrop.shader=null; backdrop.color=(opacity/3 shl 24) or 0x00282D3A
        }
        canvas.drawRoundRect(boundsF,round,round,backdrop)
        tint.alpha=opacity; canvas.drawRoundRect(boundsF,round,round,tint)
        edge.alpha=opacity; canvas.drawRoundRect(rim,(round-edge.strokeWidth/2).coerceAtLeast(0f),(round-edge.strokeWidth/2).coerceAtLeast(0f),edge)
    }
    override fun getOutline(outline:Outline) {
        if(!bounds.isEmpty) outline.setRoundRect(bounds,min(radius,bounds.height()/2f))
    }
    override fun setAlpha(alpha:Int) { if(opacity!=alpha) { opacity=alpha; invalidateSelf() } }
    override fun setColorFilter(colorFilter:ColorFilter?) { }
    @Deprecated("Required by Drawable") override fun getOpacity()=PixelFormat.TRANSLUCENT
}

/** A quick settle with a small overshoot, without a per-frame physics engine. */
internal val glassSpring=Interpolator { t ->
    if(t>=1f) 1f else (1f-(1f-t)*(1f-t)*exp(-3.8f*t)*kotlin.math.cos(8f*t))
}
internal fun glassMotionEnabled()=ValueAnimator.areAnimatorsEnabled()
