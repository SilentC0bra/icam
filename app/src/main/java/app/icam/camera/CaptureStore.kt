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

internal data class CaptureItem(val uri:Uri, val video:Boolean, val publicFile:Boolean, val name:String, val plainFallback:Boolean = false, val raw:Uri? = null, val burstId:String? = null, val burstCount:Int = 0)
internal class CaptureStore(private val context:Context) {
    private val prefs=context.getSharedPreferences("captures",0)
    private val resolver=context.contentResolver
    val bursts=BurstStore(context)

    fun galleryItems(): List<CaptureItem> = (items()+bursts.groups()).sortedByDescending { item ->
        item.burstId?.split('_',limit=3)?.getOrNull(1)?.toLongOrNull()
            ?: runCatching { SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).parse(item.name.substringAfter('_').substringBefore('.'))?.time }.getOrNull()
            ?: 0L
    }

    /** Same color-style behavior as a regular shot, with an original-color fallback if needed. */
    fun saveBurstFrame(id:String, ordinal:Int, source:File, style:PhotoStyle):Boolean {
        var styled:File?=null
        try {
            val candidate=if(style==PhotoStyle.ORIGINAL) null else runCatching {
                File.createTempFile("styled_",".jpg",context.cacheDir).also { styled=it; applyStyle(source,it,style) }
            }.getOrNull()
            bursts.save(id,ordinal,candidate?:source)
            return candidate==null&&style!=PhotoStyle.ORIGINAL
        } finally { styled?.delete() }
    }
    var style:PhotoStyle
        get()=runCatching { PhotoStyle.valueOf(prefs.getString("style","ORIGINAL")!!) }.getOrDefault(PhotoStyle.ORIGINAL)
        set(v){ prefs.edit().putString("style",v.name).apply() }
    fun items(): List<CaptureItem> = runCatching {
        val a=JSONArray(prefs.getString("items","[]"))
        (0 until a.length()).mapNotNull { index ->
            a.optJSONObject(index)?.let { CaptureItem(Uri.parse(it.getString("uri")),it.getBoolean("video"),it.getBoolean("public"),it.getString("name"),raw=it.optString("raw").takeIf(String::isNotBlank)?.let(Uri::parse)) }
        }
    }.getOrDefault(emptyList())
    @Synchronized private fun add(item:CaptureItem) = writeItems((listOf(item)+items()).take(100))
    private fun writeItems(list:List<CaptureItem>){
        val a=JSONArray()
        list.forEach {
            a.put(JSONObject().put("uri",it.uri.toString()).put("video",it.video).put("public",it.publicFile)
                .put("name",it.name).put("raw",it.raw?.toString()))
        }
        prefs.edit().putString("items",a.toString()).apply()
    }

    /** The gallery never requests access to the entire photo library. Delete only an indexed icam photo. */
    @Synchronized fun deletePhoto(candidate:CaptureItem) {
        val before=items()
        val confirmed=before.singleOrNull { it.uri==candidate.uri && it.name==candidate.name && it.raw==candidate.raw && !it.video }
            ?: throw IOException("This photo is no longer in Recent captures")
        if(!confirmed.name.matches(Regex("IMG_[0-9]{8}_[0-9]{6}_[0-9]{3}\\.jpg"))) throw IOException("Not an icam photo")
        // Validate both locations before deleting. A RAW companion is part of this one capture.
        checkedPhotoUri(confirmed.uri,confirmed.name,confirmed.publicFile)
        val rawName=confirmed.name.removeSuffix(".jpg")+".dng"
        confirmed.raw?.let { checkedPhotoUri(it,rawName,confirmed.publicFile) }
        confirmed.raw?.let { removePhoto(it,rawName,confirmed.publicFile) }
        try {
            removePhoto(confirmed.uri,confirmed.name,confirmed.publicFile)
        } catch(e:Exception) {
            if(confirmed.raw!=null) writeItems(before.map { if(it.uri==confirmed.uri) it.copy(raw=null) else it })
            throw e
        }
        writeItems(before.filterNot { it.uri==confirmed.uri })
    }
    private fun checkedPhotoUri(uri:Uri,name:String,publicFile:Boolean){
        val p=uri.pathSegments
        val media=Build.VERSION.SDK_INT>=29 && publicFile && uri.authority==MediaStore.AUTHORITY &&
            p.size==4 && p[0]==MediaStore.VOLUME_EXTERNAL_PRIMARY && p[1]=="images" && p[2]=="media" && p[3].toLongOrNull()!=null
        val app=uri.authority==context.packageName+".media" && p==listOf(if(publicFile) "legacy_photos" else "captures",name)
        if(uri.scheme!="content" || (!media&&!app)) throw IOException("Not an icam storage location")
        if(media) {
            val columns=arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,MediaStore.MediaColumns.RELATIVE_PATH,MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
            val matches=resolver.query(uri,columns,null,null,null)?.use {
                it.moveToFirst() && it.getString(0)==name && it.getString(1)?.trimEnd('/')=="DCIM/icam" && it.getString(2)==context.packageName
            } ?: false
            if(!matches) throw IOException("Not the original icam photo")
        }
    }
    @Suppress("DEPRECATION")
    private fun removePhoto(uri:Uri,name:String,publicFile:Boolean){
        if(resolver.delete(uri,null,null)!=1) throw IOException("Photo couldn't be removed")
        if(Build.VERSION.SDK_INT<=28 && publicFile) {
            val path=File(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),"icam"),name)
            runCatching { MediaScannerConnection.scanFile(context,arrayOf(path.absolutePath),null,null) }
        }
    }

    fun savePair(jpeg:File,raw:File):CaptureItem {
        require(jpeg.length()>0 && raw.length()>0)
        val stem="IMG_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(Date())}"
        val jpegName="$stem.jpg"; val rawName="$stem.dng"
        fun pair(save:(File,String,String)->CaptureItem):CaptureItem {
            val first=save(raw,rawName,"image/x-adobe-dng")
            try { return save(jpeg,jpegName,"image/jpeg").copy(raw=first.uri) }
            catch(e:Exception) { runCatching { removePhoto(first.uri,rawName,first.publicFile) }; throw e }
        }
        val item=when {
            Build.VERSION.SDK_INT>=29 -> runCatching { pair { f,n,m -> publishMediaStore(f,n,m,false) } }.getOrElse {
                pair { f,n,_ -> keepPrivate(f,n,false) }
            }
            androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.WRITE_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED ->
                runCatching { pair { f,n,m -> publishLegacy(f,n,m,false) } }.getOrElse { pair { f,n,_ -> keepPrivate(f,n,false) } }
            else -> pair { f,n,_ -> keepPrivate(f,n,false) }
        }
        add(item)
        return item
    }
    fun save(file:File,video:Boolean,style:PhotoStyle,videoExport60:Boolean=false): CaptureItem {
        val ext=if(video) "mp4" else "jpg"
        val mime=if(video) "video/mp4" else "image/jpeg"
        val prefix=if(videoExport60) "VID_60FPS" else if(video) "VID" else "IMG"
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

internal class GalleryView(context: Context, private val store:CaptureStore, initialItems:List<CaptureItem>, private val close:()->Unit, private val changed:()->Unit):FrameLayout(context) {
    private val items=initialItems.toMutableList()
    private val media=FrameLayout(context)
    private val executor=Executors.newSingleThreadExecutor()
    private val title=context.label("",14f)
    private var position=0
    private var token=0
    private var disposed=false
    private var video:VideoView?=null
    private lateinit var deleteAction: TextView
    private lateinit var shareAction: TextView
    private lateinit var reviewAction: TextView
    private lateinit var keepAllAction: TextView
    private lateinit var keepSelectedAction: TextView
    private lateinit var deleteBurstAction: TextView
    private lateinit var toggleAction: TextView
    private lateinit var subtitle: TextView
    private lateinit var compareAction:TextView
    private var comparison: BurstCompareView?=null
    private var comparing=false
    private var frames=emptyList<CaptureItem>()
    private var inspecting:String?=null
    private var framePosition=0
    private val selected=linkedSetOf<String>()
    private var deleting=false
    private var deleteDialog:android.app.AlertDialog?=null
    init {
        background=context.camTheme.backdrop(); isClickable=true; isFocusable=true
        addView(media,LayoutParams(-1,-1).apply { topMargin=context.dp(86); bottomMargin=context.dp(144) })
        subtitle=context.label("",12f,context.camTheme.muted)
        addView(subtitle,LayoutParams(-1,context.dp(26),Gravity.TOP).apply { topMargin=context.dp(61); leftMargin=context.dp(16); rightMargin=context.dp(16) })
        addView(title,LayoutParams(-1,context.dp(46),Gravity.TOP).apply{topMargin=context.dp(27);leftMargin=context.dp(55); rightMargin=context.dp(55)})
        addView(Glyph(context,"close","Close gallery").apply{setOnClickListener{ if(!back()) close() }}, LayoutParams(context.dp(45),context.dp(45),Gravity.TOP or Gravity.START).apply{topMargin=context.dp(26);marginStart=context.dp(9)})
        val actions=LinearLayout(context).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER }
        addView(actions,LayoutParams(-1,context.dp(60),Gravity.BOTTOM).apply {bottomMargin=context.dp(20)})
        val burstActions=LinearLayout(context).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER; setPadding(context.dp(8),0,context.dp(8),0) }
        addView(burstActions,LayoutParams(-1,context.dp(55),Gravity.BOTTOM).apply { bottomMargin=context.dp(80) })
        fun action(parent:LinearLayout, label:String,block:()->Unit): TextView {
            val button=context.label(label,13f).apply {
                background=context.camTheme.surface(context,22)
                setOnClickListener{if(!deleting) block()}
            }
            parent.addView(button,LinearLayout.LayoutParams(0,context.dp(43),1f).apply {marginStart=context.dp(5); marginEnd=context.dp(5)})
            return button
        }
        action(actions,"Newer") { step(-1) }
        shareAction=action(actions,"Share") { displayed()?.let(::share) }
        deleteAction=action(actions,"Delete",::confirmDelete).apply { setTextColor(if(context.camTheme==CamTheme.WHITE) 0xFF971D19.toInt() else 0xFFFF9E8D.toInt()); contentDescription=context.word("Delete this photo") }
        toggleAction=action(actions,"Select") {
            if(inspecting!=null) displayed()?.let { frame ->
                if(!selected.add(frame.name)) selected.remove(frame.name)
                showBurstControls()
            }
        }
        action(actions,"Older") { step(1) }
        reviewAction=action(burstActions,"Open burst",::openBurst).apply { setTextColor(context.camTheme.accent) }
        keepAllAction=action(burstActions,"Keep all") { leaveBurst(); Toast.makeText(context,context.word("All burst photos kept"),Toast.LENGTH_SHORT).show() }
        keepSelectedAction=action(burstActions,"Keep selected",::confirmKeepSelected).apply { setTextColor(context.camTheme.accent) }
        deleteBurstAction=action(burstActions,"Delete burst",::confirmDeleteBurst).apply {
            setTextColor(if(context.camTheme==CamTheme.WHITE) 0xFF971D19.toInt() else 0xFFFF9E8D.toInt()); contentDescription=context.word("Delete this entire burst")
        }
        compareAction=action(burstActions,"Compare",::compareBurst).apply { setTextColor(context.camTheme.accent) }
        load()
    }
    private fun compareBurst() {
        if(comparing || comparison!=null || selected.size!=2 || inspecting==null) return
        val picks=frames.withIndex().filter { it.value.name in selected }
        if(picks.size!=2) return
        val key=inspecting; val names=selected.toSet(); comparing=true; showBurstControls()
        executor.execute {
            val first=runCatching { store.bitmap(picks[0].value,2560) }.getOrNull()
            val second=runCatching { store.bitmap(picks[1].value,2560) }.getOrNull()
            post {
                comparing=false
                if(!disposed && key==inspecting && names==selected) {
                    showBurstControls()
                    if(first!=null && second!=null) {
                        val view=BurstCompareView(context,listOf(first,second),picks.map { it.index+1 },::closeComparison)
                        comparison=view; addView(view,LayoutParams(-1,-1)); view.requestFocus(); return@post
                    }
                    Toast.makeText(context,context.word("Couldn't open both photos."),Toast.LENGTH_SHORT).show()
                }
                first?.recycle(); second?.recycle()
            }
        }
    }
    private fun closeComparison() { comparison?.let { removeView(it) }; comparison=null }
    private fun share(item:CaptureItem) {
        if(item.video) { shareOriginal(item); return }
        android.app.AlertDialog.Builder(context).setTitle(context.word("Share photo"))
            .setItems(arrayOf(context.word("Share original"),context.word("Share JPEG copy without location"))) { _, i ->
                if(i==0) shareOriginal(item) else executor.execute {
                    val copy=runCatching { PrivatePhotoShare.copy(context,item.uri) }
                    post { if(!disposed) copy.onSuccess { safe -> shareOriginal(item.copy(uri=safe,raw=null)) }
                        .onFailure { Toast.makeText(context,context.word("Couldn't make a location-free copy. Nothing shared."),Toast.LENGTH_SHORT).show() } }
                }
            }.setNegativeButton(context.word("Cancel"),null).show()
    }
    private fun shareOriginal(item:CaptureItem) {
        val type=if(item.video) "video/mp4" else "image/jpeg"
        val send=if(item.raw==null) Intent(Intent.ACTION_SEND).apply {
            this.type=type; putExtra(Intent.EXTRA_STREAM,item.uri); clipData=ClipData.newUri(context.contentResolver,item.name,item.uri)
        } else Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            this.type="image/*"; putParcelableArrayListExtra(Intent.EXTRA_STREAM,arrayListOf(item.uri,item.raw))
            clipData=ClipData.newUri(context.contentResolver,item.name,item.uri).apply { addItem(ClipData.Item(item.raw)) }
        }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(Intent.createChooser(send,context.word("Share capture"))) }
            .onFailure { Toast.makeText(context,context.word("Can't share this capture"),Toast.LENGTH_SHORT).show() }
    }
    private fun displayed() = if(inspecting==null) items.getOrNull(position) else frames.getOrNull(framePosition)
    private fun step(delta:Int) {
        if(deleting) return
        if(inspecting!=null) {
            val next=framePosition+delta
            if(next in frames.indices) { framePosition=next; load() }
        } else {
            val next=position+delta
            if(next in items.indices) { position=next; load() }
        }
    }
    private fun openBurst() {
        val id=items.getOrNull(position)?.burstId ?: return
        frames=store.bursts.frames(id)
        if(frames.isEmpty()) { Toast.makeText(context,context.word("Burst unavailable"),Toast.LENGTH_SHORT).show(); return }
        inspecting=id; framePosition=0; selected.clear(); load()
    }
    private fun leaveBurst() {
        val id=inspecting ?: return
        val updated=store.galleryItems()
        val matching=updated.indexOfFirst { it.burstId==id }
        items.clear(); items.addAll(updated)
        inspecting=null; frames=emptyList(); selected.clear()
        if(items.isEmpty()) { close(); return }
        position=if(matching>=0) matching else position.coerceAtMost(items.lastIndex)
        load()
    }
    fun back():Boolean {
        if(comparison!=null) { closeComparison(); return true }
        if(deleting) return true
        if(inspecting==null) return false
        leaveBurst(); return true
    }
    private fun confirmKeepSelected() {
        val id=inspecting ?: return
        if(deleting||selected.isEmpty()||deleteDialog?.isShowing==true) return
        if(selected.size==frames.size) { leaveBurst(); Toast.makeText(context,context.word("All burst photos kept"),Toast.LENGTH_SHORT).show(); return }
        val keep=selected.toSet()
        val reviewed=frames.map { it.name }.toSet()
        val remove=reviewed.size-keep.size
        val dialog=android.app.AlertDialog.Builder(context).setTitle(context.word("Keep selected photos?"))
            .setMessage(context.word("Keep %1\$d and permanently delete %2\$d other photos?",keep.size,remove))
            .setNegativeButton(context.word("Cancel"),null).setPositiveButton(context.word("Keep selected")) { _,_ ->
                if(disposed||deleting||inspecting!=id) return@setPositiveButton
                deleting=true; showBurstControls()
                executor.execute {
                    val result=runCatching { store.bursts.keepSelected(id,keep,reviewed) }
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        changed()
                        if(!disposed){
                            deleting=false; leaveBurst()
                            val feedback=if(result.getOrNull()==0) "${keep.size} ${if(keep.size==1) "photo" else "photos"} kept" else
                                "Couldn't remove all unselected photos. Check this burst again."
                            Toast.makeText(context,context.word(feedback),Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.create()
        deleteDialog=dialog
        dialog.setOnDismissListener { if(deleteDialog===dialog) deleteDialog=null }
        dialog.show()
    }
    private fun confirmDeleteBurst() {
        val id=inspecting ?: return
        if(deleting||frames.isEmpty()||deleteDialog?.isShowing==true) return
        val reviewed=frames.map { it.name }.toSet()
        val count=reviewed.size
        val dialog=android.app.AlertDialog.Builder(context).setTitle(context.word("Delete this burst?"))
            .setMessage(context.word("Permanently delete %d photos in this burst? Other captures won't be affected.",count))
            .setNegativeButton(context.word("Cancel"),null).setPositiveButton(context.word("Delete burst")) { _,_ ->
                if(disposed||deleting||inspecting!=id) return@setPositiveButton
                deleting=true; showBurstControls()
                executor.execute {
                    val result=runCatching { store.bursts.deleteGroup(id,reviewed) }
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        changed()
                        if(!disposed){
                            deleting=false; leaveBurst()
                            val feedback=if(result.getOrNull()==0) "Burst deleted" else "Couldn't delete the whole burst. Review the remaining photos."
                            Toast.makeText(context,context.word(feedback),Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.create()
        deleteDialog=dialog
        dialog.setOnDismissListener { if(deleteDialog===dialog) deleteDialog=null }
        dialog.show()
    }
    private fun showBurstControls() {
        val group=items.getOrNull(position)?.takeIf { it.burstId!=null }
        val reviewing=inspecting!=null
        reviewAction.visibility=if(group!=null&&!reviewing) View.VISIBLE else View.GONE
        keepAllAction.visibility=if(reviewing) View.VISIBLE else View.GONE
        keepSelectedAction.visibility=keepAllAction.visibility
        deleteBurstAction.visibility=keepAllAction.visibility
        deleteBurstAction.isEnabled=!deleting
        toggleAction.visibility=keepAllAction.visibility
        keepSelectedAction.isEnabled=selected.isNotEmpty()&&!deleting
        keepSelectedAction.alpha=if(keepSelectedAction.isEnabled) 1f else .44f
        compareAction.visibility=keepAllAction.visibility
        compareAction.isEnabled=selected.size==2&&!deleting&&!comparing
        compareAction.alpha=if(compareAction.isEnabled) 1f else .46f
        compareAction.contentDescription=context.word(if(compareAction.isEnabled) "Compare selected photos" else "Select two photos to compare")
        keepAllAction.isEnabled=!deleting; toggleAction.isEnabled=!deleting
        val checked=displayed()?.name in selected
        toggleAction.text=context.word(if(checked) "✓ Selected" else "Select")
        toggleAction.contentDescription=context.word(if(checked) "Deselect this burst photo" else "Select this burst photo")
        toggleAction.setTextColor(if(checked) context.camTheme.accent else context.camTheme.text)
        subtitle.text=when {
            reviewing -> context.word("Photo %1\$d of %2\$d · %3\$d selected",framePosition+1,frames.size,selected.size)
            group!=null -> context.word("%d photos · Open to review",group.burstCount)
            else -> ""
        }
    }
    private fun confirmDelete() {
        val selected=items.getOrNull(position)?.takeUnless { it.video||it.burstId!=null||inspecting!=null } ?: return
        val confirmation=if(selected.raw==null) "Delete this photo from your device? This can't be undone."
            else "Delete this photo's JPEG and RAW files from your device? This can't be undone."
        if(deleteDialog?.isShowing==true) return
        val dialog=android.app.AlertDialog.Builder(context).setTitle(context.word("Delete photo?")).setMessage(context.word(confirmation))
            .setNegativeButton(context.word("Cancel"),null).setPositiveButton(context.word("Delete")) { _,_ ->
                if(disposed||deleting||items.getOrNull(position)!=selected) return@setPositiveButton
                deleting=true; deleteAction.isEnabled=false
                executor.execute {
                    val result=runCatching { store.deletePhoto(selected) }
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        changed()
                        if(!disposed) {
                            deleting=false; deleteAction.isEnabled=true
                            result.onSuccess {
                                items.remove(selected)
                                if(items.isEmpty()) { close(); return@post }
                                position=position.coerceAtMost(items.lastIndex)
                                load()
                            }.onFailure {
                                // An interrupted RAW pair operation can leave the JPEG, so re-read the index.
                                items.clear(); items.addAll(store.galleryItems())
                                if(items.isEmpty()) close() else { position=position.coerceAtMost(items.lastIndex); load() }
                                Toast.makeText(context,context.word("The selected photo couldn't be fully deleted."),Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }.create()
        deleteDialog=dialog
        dialog.setOnDismissListener { if(deleteDialog===dialog) deleteDialog=null }
        dialog.show()
    }
    private fun load(){
        val item=displayed() ?: return
        val ticket=++token
        val isCover=item.burstId!=null
        deleteAction.visibility=if(item.video||isCover||inspecting!=null) View.GONE else View.VISIBLE
        shareAction.visibility=if(isCover) View.GONE else View.VISIBLE
        title.text=if(inspecting!=null) context.word("BURST REVIEW") else
            "${context.word(if(isCover) "BURST" else if(item.video && item.name.startsWith("VID_60FPS_")) "60 FPS COPY" else if(item.video) "VIDEO" else if(item.raw!=null) "RAW + JPEG" else "PHOTO")}  ${position+1} / ${items.size}"
        showBurstControls()
        (media.layoutParams as LayoutParams).let {
            it.topMargin=context.dp(if(isCover||inspecting!=null) 86 else 74)
            it.bottomMargin=context.dp(if(isCover||inspecting!=null) 144 else 92)
            media.layoutParams=it
        }
        video?.stopPlayback(); video=null; media.removeAllViews()
        if(item.video){
            val stage=VideoView(context)
            media.addView(stage,LayoutParams(-1,-1,Gravity.CENTER))
            val controller=MediaController(context).apply{setAnchorView(stage)}
            stage.setMediaController(controller); stage.setVideoURI(item.uri)
            stage.setOnPreparedListener { stage.seekTo(1); controller.show(1800) }
            stage.setOnErrorListener { _,_,_-> Toast.makeText(context,context.word("Video unavailable"),Toast.LENGTH_SHORT).show(); true }
            video=stage
            return
        }
        val image=ImageView(context).apply{scaleType=ImageView.ScaleType.FIT_CENTER; contentDescription=item.name}
        media.addView(image,LayoutParams(-1,-1,Gravity.CENTER))
        var down=0f
        if(isCover) image.setOnClickListener { if(!deleting) openBurst() }
        image.setOnTouchListener{_,e->
            if(e.actionMasked==MotionEvent.ACTION_DOWN) down=e.x
            if(e.actionMasked==MotionEvent.ACTION_UP){
                val delta=e.x-down
                when {
                    delta*(if(context.camRtl) -1f else 1f)>context.dp(50) -> step(-1)
                    delta*(if(context.camRtl) -1f else 1f) < -context.dp(50) -> step(1)
                    else -> image.performClick()
                }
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
    fun release(){
        disposed=true; token++; closeComparison(); deleteDialog?.dismiss(); video?.stopPlayback(); executor.shutdown()
        media.removeAllViews()
    }
}
