package app.icam.camera

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.camera.view.PreviewView
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.*

internal enum class PhotoStyle(val label:String, val color:FloatArray?) {
    ORIGINAL("Original",null),
    VIVID("Vivid", ColorMatrix().apply{setSaturation(1.28f)}.array.clone()),
    WARM("Warm",floatArrayOf(1.04f,.02f,0f,0f,5f, .01f,1f,0f,0f,0f, 0f,.02f,.90f,0f,0f, 0f,0f,0f,1f,0f)),
    COOL("Cool",floatArrayOf(.91f,.02f,0f,0f,0f, 0f,1f,.01f,0f,0f, 0f,.01f,1.07f,0f,4f, 0f,0f,0f,1f,0f)),
    MONO("Mono",ColorMatrix().apply{setSaturation(0f)}.array.clone());
    fun filter(): ColorMatrixColorFilter? = color?.let { ColorMatrixColorFilter(it) }
}
internal fun PreviewView.setRenderEffectCompat(style: PhotoStyle) {
    if (Build.VERSION.SDK_INT >= 31) setRenderEffect(style.filter()?.let { RenderEffect.createColorFilterEffect(it) })
}

internal data class CaptureItem(val uri:Uri, val video:Boolean, val publicFile:Boolean, val name:String, val plainFallback:Boolean = false)
internal class CaptureStore(private val context:Context) {
    private val prefs=context.getSharedPreferences("captures",0)
    private val resolver=context.contentResolver
    var style:PhotoStyle
        get()=runCatching { PhotoStyle.valueOf(prefs.getString("style","ORIGINAL")!!) }.getOrDefault(PhotoStyle.ORIGINAL)
        set(v){ prefs.edit().putString("style",v.name).apply() }
    fun items(): List<CaptureItem> = runCatching {
        val a=JSONArray(prefs.getString("items","[]"))
        (0 until a.length()).mapNotNull { index ->
            a.optJSONObject(index)?.let { CaptureItem(Uri.parse(it.getString("uri")),it.getBoolean("video"),it.getBoolean("public"),it.getString("name")) }
        }
    }.getOrDefault(emptyList())
    @Synchronized private fun add(item:CaptureItem){
        val a=JSONArray()
        (listOf(item)+items()).take(100).forEach {
            a.put(JSONObject().put("uri",it.uri.toString()).put("video",it.video).put("public",it.publicFile).put("name",it.name))
        }
        prefs.edit().putString("items",a.toString()).apply()
    }
    fun save(file:File,video:Boolean,style:PhotoStyle): CaptureItem {
        val ext=if(video) "mp4" else "jpg"
        val mime=if(video) "video/mp4" else "image/jpeg"
        val prefix=if(video) "VID" else "IMG"
        val name="${prefix}_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(Date())}.$ext"
        var temporary:File?=null
        try {
            val styled=if(!video && style!=PhotoStyle.ORIGINAL) {
                runCatching {
                    temporary=File.createTempFile("styled_",".jpg",context.cacheDir)
                    applyStyle(file,temporary!!,style)
                    temporary
                }.getOrNull()
            } else null
            val fallback=styled==null&&!video&&style!=PhotoStyle.ORIGINAL
            val source=styled?:file
            val item=when {
                Build.VERSION.SDK_INT>=29 -> try { publishMediaStore(source,name,mime,video) } catch (_:IOException) { keepPrivate(source,name,video) }
                androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.WRITE_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED -> {
                    runCatching { publishLegacy(source,name,mime,video) }.getOrElse { keepPrivate(source,name,video) }
                }
                else -> keepPrivate(source,name,video)
            }.copy(plainFallback=fallback)
            add(item)
            return item
        } finally { temporary?.delete() }
    }
    private fun publishMediaStore(file:File,name:String,mime:String,video:Boolean):CaptureItem {
        val collection=if(video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values=ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,name)
            put(MediaStore.MediaColumns.MIME_TYPE,mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH,(if(video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_DCIM)+"/icam")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        val uri=resolver.insert(collection,values)?:throw IOException("Media store full or unavailable")
        try {
            val out=resolver.openOutputStream(uri)?:throw IOException("Cannot open output")
            out.use { sink -> file.inputStream().use { it.copyTo(sink) } }
            if(resolver.update(uri,ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING,0) },null,null)!=1) throw IOException("Could not publish item")
        } catch(e:Exception) { runCatching{resolver.delete(uri,null,null)}; throw e }
        return CaptureItem(uri,video,true,name)
    }
    @Suppress("DEPRECATION")
    private fun publishLegacy(file:File,name:String,mime:String,video:Boolean):CaptureItem {
        val folder=File(Environment.getExternalStoragePublicDirectory(if(video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_DCIM),"icam")
        if(!folder.isDirectory && !folder.mkdirs()) throw IOException("Can't open media folder")
        val copy=File(folder,name)
        try {
            file.copyTo(copy)
            val uri=FileProvider.getUriForFile(context,context.packageName+".media",copy)
            runCatching { MediaScannerConnection.scanFile(context,arrayOf(copy.absolutePath),arrayOf(mime),null) }
            return CaptureItem(uri,video,true,name)
        } catch(e:Exception) { copy.delete(); throw e }
    }

    private fun keepPrivate(file:File,name:String,video:Boolean):CaptureItem {
        val folder=File(context.filesDir,"captures")
        if(!folder.isDirectory && !folder.mkdirs()) throw IOException("Can't open private capture folder")
        val out=File(folder,name)
        try { file.copyTo(out) } catch(e:Exception) { out.delete(); throw e }
        return CaptureItem(FileProvider.getUriForFile(context,context.packageName+".media",out),video,false,name)
    }
    private fun applyStyle(src:File,out:File,style:PhotoStyle) {
        val dimensions=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(src.absolutePath,dimensions)
        val runtime=Runtime.getRuntime()
        val available=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
        val estimate=dimensions.outWidth.toLong()*dimensions.outHeight*9L
        if(dimensions.outWidth<1||dimensions.outHeight<1||available-10_000_000L<estimate) throw IOException("Insufficient memory for full-resolution style")
        val primary=BitmapFactory.decodeFile(src.absolutePath)?:throw IOException("Bad image")
        var styled:Bitmap?=null
        try {
            styled=Bitmap.createBitmap(primary.width,primary.height,Bitmap.Config.ARGB_8888)
            Canvas(styled).drawBitmap(primary,0f,0f,Paint(Paint.ANTI_ALIAS_FLAG).apply{colorFilter=style.filter()})
            out.outputStream().use { if(!styled.compress(Bitmap.CompressFormat.JPEG,100,it)) throw IOException("Encoding failed") }
            val a=ExifInterface(src); val b=ExifInterface(out)
            for(tag in arrayOf(ExifInterface.TAG_ORIENTATION,ExifInterface.TAG_DATETIME,ExifInterface.TAG_DATETIME_ORIGINAL,ExifInterface.TAG_F_NUMBER,ExifInterface.TAG_EXPOSURE_TIME,ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,ExifInterface.TAG_FOCAL_LENGTH)) {
                a.getAttribute(tag)?.let { b.setAttribute(tag,it) }
            }
            b.saveAttributes()
        } finally { primary.recycle(); styled?.recycle() }
    }
    fun bitmap(item:CaptureItem,max:Int):Bitmap? {
        if(item.video) {
            val player=MediaMetadataRetriever()
            try {
                player.setDataSource(context,item.uri)
                return if(Build.VERSION.SDK_INT>=27) player.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,max,max)
                else player.getFrameAtTime(0)?.let{ frame ->
                    val ratio=max.toFloat()/max(frame.width,frame.height)
                    if(ratio>=1f) frame else Bitmap.createScaledBitmap(frame,max(1,(frame.width*ratio).roundToInt()),max(1,(frame.height*ratio).roundToInt()),true).also { if(it!==frame) frame.recycle() }
                }
            } finally { player.release() }
        }
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        resolver.openInputStream(item.uri)?.use{BitmapFactory.decodeStream(it,null,options)}
        var factor=1
        while(max(options.outWidth,options.outHeight)/factor>max*2) factor*=2
        options.inJustDecodeBounds=false; options.inSampleSize=factor
        val simple=resolver.openInputStream(item.uri)?.use{BitmapFactory.decodeStream(it,null,options)}?:return null
        val (rotation,flipped)=runCatching { resolver.openInputStream(item.uri)?.use{stream->ExifInterface(stream).let { it.rotationDegrees to it.isFlipped }} }.getOrNull()?: (0 to false)
        if(rotation==0&&!flipped) return simple
        val matrix=Matrix().apply{ if(flipped) setScale(-1f,1f); postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(simple,0,0,simple.width,simple.height,matrix,true).also { if(it!==simple) simple.recycle() }
    }
}

internal class GalleryView(context: Context, private val store:CaptureStore, private val items:List<CaptureItem>, close:()->Unit):FrameLayout(context) {
    private val media=FrameLayout(context)
    private val executor=Executors.newSingleThreadExecutor()
    private val title=context.label("",14f)
    private var position=0
    private var token=0
    private var disposed=false
    private var video:VideoView?=null
    init {
        setBackgroundColor(0xFF080808.toInt()); isClickable=true; isFocusable=true
        addView(media,LayoutParams(-1,-1).apply { topMargin=context.dp(74); bottomMargin=context.dp(92) })
        addView(title,LayoutParams(-1,context.dp(46),Gravity.TOP).apply{topMargin=context.dp(27);leftMargin=context.dp(55); rightMargin=context.dp(55)})
        addView(Glyph(context,"close","Close gallery").apply{setOnClickListener{close()}}, LayoutParams(context.dp(45),context.dp(45),Gravity.TOP or Gravity.LEFT).apply{topMargin=context.dp(26);leftMargin=context.dp(9)})
        val actions=LinearLayout(context).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER }
        addView(actions,LayoutParams(-1,context.dp(60),Gravity.BOTTOM).apply {bottomMargin=context.dp(20)})
        fun action(label:String,block:()->Unit) {
            actions.addView(context.label(label,13f).apply { background=pill(0xFF292928.toInt(),context.dp(22).toFloat()); setOnClickListener{block()} },
                LinearLayout.LayoutParams(0,context.dp(43),1f).apply {marginStart=context.dp(5); marginEnd=context.dp(5)})
        }
        action("Newer") { if(position>0){ position--; load() } }
        action("Share") {
            val item=items[position]; val type=if(item.video) "video/mp4" else "image/jpeg"
            val send=Intent(Intent.ACTION_SEND).apply{this.type=type; putExtra(Intent.EXTRA_STREAM,item.uri); clipData=ClipData.newUri(context.contentResolver,item.name,item.uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            context.startActivity(Intent.createChooser(send,"Share capture"))
        }
        action("Older") { if(position<items.lastIndex){ position++; load() } }
        load()
    }
    private fun load(){
        val item=items[position]; val ticket=++token
        title.text="${if(item.video) "VIDEO" else "PHOTO"}  ${position+1} / ${items.size}"
        video?.stopPlayback(); video=null; media.removeAllViews()
        if(item.video){
            val stage=VideoView(context)
            media.addView(stage,LayoutParams(-1,-1,Gravity.CENTER))
            val controller=MediaController(context).apply{setAnchorView(stage)}
            stage.setMediaController(controller); stage.setVideoURI(item.uri)
            stage.setOnPreparedListener { stage.seekTo(1); controller.show(1800) }
            stage.setOnErrorListener { _,_,_-> Toast.makeText(context,"Video unavailable",Toast.LENGTH_SHORT).show(); true }
            video=stage
            return
        }
        val image=ImageView(context).apply{scaleType=ImageView.ScaleType.FIT_CENTER; contentDescription=item.name}
        media.addView(image,LayoutParams(-1,-1,Gravity.CENTER))
        var down=0f
        image.setOnTouchListener{_,e->
            if(e.actionMasked==MotionEvent.ACTION_DOWN) down=e.x
            if(e.actionMasked==MotionEvent.ACTION_UP){
                val delta=e.x-down
                val next=if(delta>context.dp(50)) position-1 else if(delta < -context.dp(50)) position+1 else position
                if(next!=position && next in items.indices){position=next;load()} else image.performClick()
            }
            true
        }
        executor.execute {
            val bitmap=runCatching { store.bitmap(item,1400) }.getOrNull()
            post { if(!disposed&&ticket==token) {
                if(bitmap!=null) image.setImageBitmap(bitmap) else media.addView(context.label("Photo unavailable",15f),LayoutParams(-1,-1))
            } else bitmap?.recycle() }
        }
    }
    fun release(){ disposed=true; token++; video?.stopPlayback(); executor.shutdown() }
}
