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
    internal data class Draft(
        val preview: Bitmap,
        val orientation: Int,
        val pixels: IntArray?,
        val mask: FloatArray?,
        val note: String?
    ) {
        val adjustable get() = mask != null && pixels != null && note == null
    }

    /** Run once per shutter press, on the capture worker. The source stays untouched. */
    fun prepare(source: File): Draft {
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(source.path,bounds)
        if(bounds.outWidth<=0||bounds.outHeight<=0) throw IOException("Cannot decode the camera JPEG")
        val exif=ExifInterface(source)
        val orientation=exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL).coerceIn(1,8)
        var sample=1
        while(max(bounds.outWidth,bounds.outHeight)/sample>960) sample*=2
        val preview=BitmapFactory.decodeFile(source.path,BitmapFactory.Options().apply { inSampleSize=sample })
            ?: throw IOException("Cannot decode portrait preview")
        if(!hasFullSizeMemory(bounds.outWidth,bounds.outHeight))
            return Draft(preview,orientation,null,null,"Not enough memory for full-resolution blur. You can save without blur.")
        return try {
            val shortEdge=min(bounds.outWidth,bounds.outHeight)
            var modelSample=1
            while(shortEdge/(modelSample*2)>=side) modelSample*=2
            val input=if(sample==modelSample) preview else BitmapFactory.decodeFile(source.path,BitmapFactory.Options().apply { inSampleSize=modelSample })
                ?: throw IOException("Cannot decode portrait input")
            val sized=Bitmap.createScaledBitmap(input,side,side,true)
            if(input!==preview && input!==sized) input.recycle()
            val oriented=display(sized,orientation)
            val pixels=IntArray(count)
            oriented.getPixels(pixels,0,side,0,0,side,side)
            if(oriented!==sized) oriented.recycle()
            if(sized!==preview) sized.recycle()
            val mask=confidence(pixels)
            when {
                mask.count { it>=.82f }<90 -> Draft(preview,orientation,null,null,"No person detected. You can save without blur.")
                mask.count { it<=.24f }<655 -> Draft(preview,orientation,null,null,"Not enough background in the frame. You can save without blur.")
                else -> Draft(preview,orientation,pixels,FloatArray(count) { i ->
                    val t=((mask[i]-.28f)/.54f).coerceIn(0f,1f)
                    t*t*(3f-2f*t)
                },null)
            }
        } catch (e:Exception) {
            android.util.Log.w("icam","Portrait segmentation unavailable",e)
            Draft(preview,orientation,null,null,"Portrait blur isn't available for this photo. You can save without blur.")
        } catch(e:LinkageError) {
            android.util.Log.w("icam","Portrait runtime unavailable",e)
            Draft(preview,orientation,null,null,"Portrait blur isn't available for this photo. You can save without blur.")
        }
    }

    fun preview(draft: Draft,strength: Int): Bitmap {
        val image=if(strength==0||!draft.adjustable) draft.preview else
            checkNotNull(draft.preview.copy(Bitmap.Config.ARGB_8888,true)).also { apply(it,draft,strength) }
        val oriented=display(image,draft.orientation)
        if(oriented!==image && image!==draft.preview) image.recycle()
        return oriented
    }

    /** Save only on explicit user action. At zero the caller copies the original JPEG directly. */
    fun render(draft: Draft,source: File,output: File,strength: Int) {
        require(strength in 1..100 && draft.adjustable)
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(source.path,bounds)
        if(!hasFullSizeMemory(bounds.outWidth,bounds.outHeight)) throw IOException("Not enough memory for full-resolution blur")
        val image=BitmapFactory.decodeFile(source.path,BitmapFactory.Options().apply {
            inMutable=true; inPreferredConfig=Bitmap.Config.ARGB_8888
        }) ?: throw IOException("Cannot decode full-size portrait")
        try {
            apply(image,draft,strength)
            output.outputStream().use { if(!image.compress(Bitmap.CompressFormat.JPEG,100,it)) throw IOException("Cannot encode portrait") }
        } finally { image.recycle() }
        val exif=ExifInterface(source)
        // Keep the camera orientation and metadata, since the pixels remain in camera coordinates.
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
    }

    private fun hasFullSizeMemory(w:Int,h:Int):Boolean {
        val memory=Runtime.getRuntime()
        val available=memory.maxMemory()-(memory.totalMemory()-memory.freeMemory())
        return w>0&&h>0&&w.toLong()*h*4+20_000_000L<=available
    }
    private fun display(input:Bitmap,orientation:Int):Bitmap {
        if(orientation==1) return input
        val flip=orientation in intArrayOf(2,4,5,7)
        val rotation=when(orientation) { 3,4 -> 180f; 5,8 -> 270f; 6,7 -> 90f; else -> 0f }
        return Bitmap.createBitmap(input,0,0,input.width,input.height,Matrix().apply {
            if(flip) setScale(-1f,1f)
            if(rotation!=0f) postRotate(rotation)
        },true)
    }
    private fun apply(image:Bitmap,draft:Draft,strength:Int) {
        val mask=checkNotNull(draft.mask)
        val pixels=checkNotNull(draft.pixels)
        val scale=strength/100f
        val radii=intArrayOf((18*scale).roundToInt().coerceAtLeast(1),
            (20*scale).roundToInt().coerceAtLeast(1),(18*scale).roundToInt().coerceAtLeast(1))
        blendInto(image,mask,background(pixels,mask,radii),draft.orientation,(strength/14f).coerceAtMost(1f))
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
    private fun background(pixels:IntArray,mask:FloatArray,radii:IntArray):Array<FloatArray> {
        val w=FloatArray(count){ (1f-mask[it]).let { x -> x*x } }
        val blurredWeight=blur(w,radii)
        return Array(3) { c ->
            val shift=16-c*8
            val ordinary=blur(FloatArray(count){ (pixels[it] shr shift and 255).toFloat() },radii)
            val background=blur(FloatArray(count){ (pixels[it] shr shift and 255)*w[it] },radii)
            FloatArray(count){ i -> if(blurredWeight[i]>.025f) background[i]/blurredWeight[i] else ordinary[i] }
        }
    }
    private fun blur(input:FloatArray,radii:IntArray):FloatArray {
        var src=input
        // Repeated linear-time box passes closely approximate a smooth Gaussian blur.
        for(radius in radii) {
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
    private fun blendInto(image:Bitmap,mask:FloatArray,bg:Array<FloatArray>,orientation:Int,mix:Float) {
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
                val weight=1f-(1f-sample(mask,a,b).coerceIn(0f,1f))*mix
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
