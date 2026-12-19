package app.icam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** CPU-only person segmentation, then background blur. No network and no stored mask. */
internal class LocalPortrait(context: Context) : Closeable {
    private val assets=context.applicationContext.assets
    private var engine: Interpreter? = null
    private val side = 256
    private val count = side * side
    internal enum class Outcome { APPLIED, NO_PERSON, NO_BACKGROUND, MEMORY }

    /** Call from the single capture worker. The source is never changed. */
    fun render(source: File, output: File): Outcome {
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(source.path,bounds)
        if(bounds.outWidth<=0||bounds.outHeight<=0) throw IOException("Cannot decode the camera JPEG")
        val memory=Runtime.getRuntime()
        val available=memory.maxMemory()-(memory.totalMemory()-memory.freeMemory())
        if(bounds.outWidth.toLong()*bounds.outHeight*4 + 20_000_000L > available) return Outcome.MEMORY
        val exif=ExifInterface(source)
        val orientation=exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL).coerceIn(1,8)
        val below=min(bounds.outWidth,bounds.outHeight)
        var sample=1
        while(below/(sample*2)>=side) sample*=2
        val small=BitmapFactory.decodeFile(source.path,BitmapFactory.Options().apply { inSampleSize=sample }) ?: throw IOException("Cannot decode portrait input")
        val sized=Bitmap.createScaledBitmap(small,side,side,true)
        if(sized!==small) small.recycle()
        val rotated=if(orientation==1) sized else Bitmap.createBitmap(sized,0,0,side,side,Matrix().apply {
            if(exif.isFlipped) setScale(-1f,1f)
            postRotate(exif.rotationDegrees.toFloat())
        },true).also { if(it!==sized) sized.recycle() }
        val pixels=IntArray(count)
        rotated.getPixels(pixels,0,side,0,0,side,side)
        rotated.recycle()
        val mask=confidence(pixels)
        if(mask.count { it>=.82f }<90) return Outcome.NO_PERSON
        if(mask.count { it<=.24f }<655) return Outcome.NO_BACKGROUND
        val smooth=FloatArray(count) { i ->
            val t=((mask[i]-.28f)/.54f).coerceIn(0f,1f)
            t*t*(3f-2f*t)
        }
        val blurred=background(pixels,smooth)
        val image=BitmapFactory.decodeFile(source.path,BitmapFactory.Options().apply {
            inMutable=true; inPreferredConfig=Bitmap.Config.ARGB_8888
        }) ?: throw IOException("Cannot decode full-size portrait")
        try {
            blendInto(image,smooth,blurred,orientation)
            output.outputStream().use { if(!image.compress(Bitmap.CompressFormat.JPEG,100,it)) throw IOException("Cannot encode portrait") }
        } finally { image.recycle() }
        // Keep the camera's orientation. Compositing was done in its original pixel coordinates.
        ExifInterface(output).apply {
            for(tag in arrayOf(ExifInterface.TAG_ORIENTATION,ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
                ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,ExifInterface.TAG_MAKE,ExifInterface.TAG_MODEL,
                ExifInterface.TAG_F_NUMBER,ExifInterface.TAG_EXPOSURE_TIME,ExifInterface.TAG_WHITE_BALANCE,
                ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,ExifInterface.TAG_FOCAL_LENGTH,ExifInterface.TAG_FLASH)) {
                exif.getAttribute(tag)?.let { setAttribute(tag,it) }
            }
            saveAttributes()
        }
        return Outcome.APPLIED
    }

    private fun confidence(pixels:IntArray):FloatArray {
        val runner=engine ?: run {
            val bytes=assets.open("portrait/selfie_segmenter.tflite").use { it.readBytes() }
            val options=Interpreter.Options().setNumThreads(2).setUseXNNPACK(true)
            val model=direct(bytes.size).apply { put(bytes); rewind() }
            Interpreter(model,options).also { next ->
                check(next.getInputTensor(0).shape().contentEquals(intArrayOf(1,side,side,3)))
                check(next.getOutputTensor(0).shape().contentEquals(intArrayOf(1,side,side,1)))
                engine=next
            }
        }
        val input=direct(count*3*4)
        for(p in pixels){ input.putFloat((p shr 16 and 255)/255f); input.putFloat((p shr 8 and 255)/255f); input.putFloat((p and 255)/255f) }
        input.rewind()
        val output=direct(count*4)
        runner.run(input,output)
        output.rewind()
        return FloatArray(count) { output.float.let { v -> if(v.isFinite()) v.coerceIn(0f,1f) else 0f } }
    }

    /** Blur only background colors so the person doesn't bleed into their own silhouette. */
    private fun background(pixels:IntArray,mask:FloatArray):Array<FloatArray> {
        val w=FloatArray(count){ (1f-mask[it]).let { x -> x*x } }
        val blurredWeight=blur(w)
        return Array(3) { c ->
            val shift=16-c*8
            val ordinary=blur(FloatArray(count){ (pixels[it] shr shift and 255).toFloat() })
            val background=blur(FloatArray(count){ (pixels[it] shr shift and 255)*w[it] })
            FloatArray(count){ i -> if(blurredWeight[i]>.025f) background[i]/blurredWeight[i] else ordinary[i] }
        }
    }
    private fun blur(input:FloatArray):FloatArray {
        var src=input
        // Repeated linear-time box passes closely approximate a smooth Gaussian blur.
        for(radius in intArrayOf(5,6,5)) {
            val across=FloatArray(count)
            val out=FloatArray(count)
            val window=2*radius+1
            for(y in 0 until side) {
                val start=y*side
                var sum=0f
                for(i in -radius..radius) sum+=src[start+max(i,0)]
                for(x in 0 until side) {
                    across[start+x]=sum/window
                    sum+=src[start+min(side-1,x+radius+1)]-src[start+max(0,x-radius)]
                }
            }
            for(x in 0 until side) {
                var sum=0f
                for(i in -radius..radius) sum+=across[max(i,0)*side+x]
                for(y in 0 until side) {
                    out[y*side+x]=sum/window
                    sum+=across[min(side-1,y+radius+1)*side+x]-across[max(0,y-radius)*side+x]
                }
            }
            src=out
        }
        return src
    }
    private fun blendInto(image:Bitmap,mask:FloatArray,bg:Array<FloatArray>,orientation:Int) {
        val row=IntArray(image.width)
        val stepsX=Array(image.width){ i -> grid(i,image.width) }
        val stepsY=Array(image.height){ i -> grid(i,image.height) }
        val revX=Array(image.width){ stepsX[it].reverse() }
        val revY=Array(image.height){ stepsY[it].reverse() }
        for(y in 0 until image.height) {
            image.getPixels(row,0,image.width,0,y,image.width,1)
            val iy=stepsY[y]
            for(x in row.indices) {
                val ix=stepsX[x]
                val a:Grid; val b:Grid
                when(orientation){
                    2 -> { a=revX[x]; b=iy }
                    3 -> { a=revX[x]; b=revY[y] }
                    4 -> { a=ix; b=revY[y] }
                    5 -> { a=iy; b=ix }
                    6 -> { a=revY[y]; b=ix }
                    7 -> { a=revY[y]; b=revX[x] }
                    8 -> { a=iy; b=revX[x] }
                    else -> { a=ix; b=iy }
                }
                val weight=sample(mask,a,b).coerceIn(0f,1f)
                if(weight>=.998f) continue
                val p=row[x]
                var q=0xff000000.toInt()
                for(channel in 0..2) {
                    val shift=16-channel*8
                    val n=((p shr shift and 255)*weight + sample(bg[channel],a,b)*(1f-weight)).roundToInt().coerceIn(0,255)
                    q=q or (n shl shift)
                }
                row[x]=q
            }
            image.setPixels(row,0,image.width,0,y,image.width,1)
        }
    }
    private data class Grid(val lo:Int,val hi:Int,val fraction:Float) {
        fun reverse()=Grid(255-hi,255-lo,1f-fraction)
    }
    private fun grid(index:Int, size:Int):Grid {
        val p=(((index+.5f)*side)/size-.5f).coerceIn(0f,side-1f)
        val lo=floor(p).toInt()
        return Grid(lo,min(side-1,lo+1),p-lo)
    }
    private fun sample(values:FloatArray,x:Grid,y:Grid):Float {
        val q=values[y.lo*side+x.lo]*(1f-x.fraction)+values[y.lo*side+x.hi]*x.fraction
        val r=values[y.hi*side+x.lo]*(1f-x.fraction)+values[y.hi*side+x.hi]*x.fraction
        return q*(1f-y.fraction)+r*y.fraction
    }
    private fun direct(size:Int):ByteBuffer=ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
    override fun close(){ engine?.close(); engine=null }
}
