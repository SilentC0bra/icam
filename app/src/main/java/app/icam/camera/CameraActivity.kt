package app.icam.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.util.Rational
import android.util.Log
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.Camera
import androidx.camera.core.resolutionselector.*
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.*

class CameraActivity : ComponentActivity() {
    private enum class Mode(val label: String) { VIDEO("VIDEO"), PHOTO("PHOTO"), PORTRAIT("PORTRAIT") }
    private enum class Ratio(val label:String, val value:Rational?) {
        NATIVE("Native",null), STANDARD("4:3", Rational(3,4)), SQUARE("1:1", Rational(1,1)), WIDE("16:9",Rational(9,16))
    }
    private lateinit var root: FrameLayout
    private lateinit var preview: PreviewView
    private lateinit var framing: FramingOverlay
    private lateinit var mask: View
    private lateinit var bar: LinearLayout
    private lateinit var zoomRow: LinearLayout
    private lateinit var info: TextView
    private lateinit var hint: TextView
    private lateinit var shutter: Glyph
    private lateinit var flip: Glyph
    private lateinit var controls: Glyph
    private lateinit var exposure: Glyph
    private lateinit var quickFlash: Glyph
    private lateinit var quickGrid: Glyph
    private lateinit var editShortcuts: TextView
    private lateinit var gallery: FrameLayout
    private lateinit var thumb: ImageView
    private lateinit var sheet: LinearLayout
    private lateinit var glass: View
    private var lastLayoutW = 0
    private var lastLayoutH = 0
    private var cutoutTop = 0
    private var cutoutBottom = 0
    private var currentMode = Mode.PHOTO
    private var ratio = Ratio.NATIVE
    private var nativeFrame = 4f/3f
    private var lens = CameraSelector.LENS_FACING_BACK
    private var flash = ImageCapture.FLASH_MODE_AUTO
    private var gridOn = false
    private var countdown = 0
    private var ticks = 0
    private var opened = false
    private var taking = false
    private var binding = false
    private var physicalRotation=Surface.ROTATION_0
    private lateinit var orientationEvents:OrientationEventListener
    private var currentZoom = 1f
    private var recording: Recording? = null
    private var stopping = false
    private var recordedNanos = 0L
    private var provider: ProcessCameraProvider? = null
    private var extensions: ExtensionsManager? = null
    private var camera: Camera? = null
    private var photo: ImageCapture? = null
    private var video: VideoCapture<Recorder>? = null
    private var viewer: FrameLayout? = null
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val captureStore by lazy { CaptureStore(applicationContext) }
    private val capturePerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(granted) setupCamera() else { binding = false; setHint("Camera permission is needed. Tap here to allow it.",true); refresh() }
    }
    private val audioPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && currentMode == Mode.VIDEO) beginRecording()
    }
    private val storagePerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { pressShutter() }
    private val main by lazy { ContextCompat.getMainExecutor(this) }

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window,false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideBars()
        createUi()
        orientationEvents=object:OrientationEventListener(this){
            override fun onOrientationChanged(a:Int) {
                if(a==ORIENTATION_UNKNOWN) return
                val rotation=when(a){ in 45..134 -> Surface.ROTATION_270; in 135..224 -> Surface.ROTATION_180; in 225..314 -> Surface.ROTATION_90; else -> Surface.ROTATION_0 }
                if(rotation!=physicalRotation){ physicalRotation=rotation; updateCaptureOrientation() }
            }
        }
        onBackPressedDispatcher.addCallback(this,object:OnBackPressedCallback(true){
            override fun handleOnBackPressed() {
                when {
                    viewer != null -> closeViewer()
                    opened -> showControls(false)
                    recording != null -> stopRecording()
                    ticks > 0 -> { ticks=0; refresh() }
                    else -> { isEnabled=false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
        if(allowed(Manifest.permission.CAMERA)) setupCamera() else capturePerm.launch(Manifest.permission.CAMERA)
        updateThumbnail()
    }
    private fun hideBars() {
        WindowInsetsControllerCompat(window,window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) { super.onWindowFocusChanged(hasFocus); if(hasFocus) hideBars() }
    override fun onStop() { super.onStop(); orientationEvents.disable(); closeViewer(); if(recording!=null) stopRecording(); ticks=0; refresh() }
    override fun onDestroy() { ui.removeCallbacksAndMessages(null); camera?.cameraInfo?.zoomState?.removeObservers(this); super.onDestroy() }
    private fun allowed(p:String) = ContextCompat.checkSelfPermission(this,p)==PackageManager.PERMISSION_GRANTED
    private fun setHint(text:String, actionable:Boolean = false) {
        hint.text=text; hint.visibility = if(text.isEmpty()) View.GONE else View.VISIBLE
        hint.isClickable=actionable
        hint.setOnClickListener(if(actionable) View.OnClickListener {
            if (!allowed(Manifest.permission.CAMERA) && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:$packageName")))
            } else if (allowed(Manifest.permission.CAMERA)) setupCamera() else capturePerm.launch(Manifest.permission.CAMERA)
        } else null)
        hint.isClickable=actionable
    }
    override fun onResume() {
        super.onResume()
        if(::orientationEvents.isInitialized && orientationEvents.canDetectOrientation()) orientationEvents.enable()
        if(::hint.isInitialized && allowed(Manifest.permission.CAMERA) && provider==null && !binding) setupCamera()
    }
    private fun msg(text:String) = Toast.makeText(this,text,Toast.LENGTH_SHORT).show()
    private fun createUi() {
        root=FrameLayout(this).apply {
            setBackgroundColor(0xFF131313.toInt())
            layoutDirection=View.LAYOUT_DIRECTION_LTR
        }
        setContentView(root)
        root.setOnApplyWindowInsetsListener { _,insets ->
            if(Build.VERSION.SDK_INT>=28) {
                cutoutTop=insets.displayCutout?.safeInsetTop ?: 0
                cutoutBottom=insets.displayCutout?.safeInsetBottom ?: 0
            }
            arrange(true)
            insets
        }
        mask=View(this).apply { background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(0xFF272929.toInt(),0xFF151615.toInt(),0xFF1B1B19.toInt())) }
        root.addView(mask,FrameLayout.LayoutParams(-1,-1))
        preview=PreviewView(this).apply { implementationMode=PreviewView.ImplementationMode.COMPATIBLE; scaleType=PreviewView.ScaleType.FILL_CENTER; setBackgroundColor(0xFF080808.toInt()) }
        root.addView(preview,FrameLayout.LayoutParams(1,1)); installGestures()
        framing=FramingOverlay(this); root.addView(framing,FrameLayout.LayoutParams(1,1))
        hint=label("",14f).apply { maxLines=3; setPadding(dp(14),dp(6),dp(14),dp(6)); background=pill(0xCE252525.toInt(),dp(18).toFloat()) }
        root.addView(hint)
        info=label("",13f).apply { letterSpacing=.06f; background=pill(GLASS,dp(15).toFloat(),0x22FFFFFF) }
        root.addView(info)
        shutter=Glyph(this,"shutter","Take photo",false).apply { setOnClickListener { pressShutter() } }
        flip=Glyph(this,"flip","Switch camera").apply { setOnClickListener { flipCamera() } }
        controls=Glyph(this,"dots","Camera controls").apply { setOnClickListener { showControls(true) } }
        exposure=Glyph(this,"exposure","Exposure").apply { setOnClickListener { showControls(true); exposureDialog() } }
        quickFlash=Glyph(this,"flash","Flash",false).apply { setOnClickListener { toggleFlash() } }
        quickGrid=Glyph(this,"grid","Grid",false).apply { setOnClickListener { toggleGrid() } }
        root.addView(shutter); root.addView(flip); root.addView(controls); root.addView(exposure); root.addView(quickFlash); root.addView(quickGrid)
        gallery=FrameLayout(this).apply {
            background=pill(0xFF292927.toInt(),dp(32).toFloat(),0x55FFFFFF); outlineProvider=ViewOutlineProvider.BACKGROUND; clipToOutline=true
            contentDescription="Recent captures"; setOnClickListener { openViewer() }
        }
        gallery.addView(Glyph(this,"photo","",false).apply { importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO },FrameLayout.LayoutParams(-1,-1))
        thumb=CircleThumbnail(this).apply { scaleType=ImageView.ScaleType.CENTER_CROP }
        gallery.addView(thumb,FrameLayout.LayoutParams(-1,-1)); root.addView(gallery)
        bar=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER; background=pill(0x99272623.toInt(),dp(28).toFloat(),0x26FFFFFF); setPadding(dp(3),0,dp(3),0) }
        root.addView(bar)
        zoomRow=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER; background=pill(0x1533332F,dp(24).toFloat()) }
        root.addView(zoomRow)
        glass=View(this).apply { setBackgroundColor(0x14000000); setOnClickListener { showControls(false) }; visibility=View.GONE }
        root.addView(glass,FrameLayout.LayoutParams(-1,-1))
        sheet=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.TOP; background=pill(0xD2393937.toInt(),dp(42).toFloat(),0x6BFFFFFF); setPadding(dp(14),0,dp(14),dp(12)); isClickable=true; visibility=View.GONE }
        root.addView(sheet)
        editShortcuts=label("Edit",12f).apply {
            background=pill(GLASS,dp(16).toFloat(),0x40FFFFFF); setOnClickListener { editShortcutsDialog() }; visibility=View.GONE
        }
        root.addView(editShortcuts)
        root.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> arrange(false) }
        setHint("Starting camera…")
        refresh()
    }
    private fun arrange(force:Boolean) {
        val w=root.width; val h=root.height
        if(w==0||h==0 || (!force && w==lastLayoutW && h==lastLayoutH)) return
        lastLayoutW=w; lastLayoutH=h
        val center=w/2
        val d=resources.displayMetrics.density
        val s=(w / (400f*d)).coerceIn(.72f,1.35f)*d
        fun u(n:Int)=(s*n).roundToInt()
        fun place(v:View, x:Int,y:Int, width:Int,height:Int) {
            if (width<1||height<1) return
            v.layoutParams=FrameLayout.LayoutParams(width,height,Gravity.TOP or Gravity.LEFT).apply { leftMargin=x; topMargin=y }
        }
        fun centerAt(v:View,x:Int,y:Int,width:Int,height:Int=width) = place(v,x-width/2,y-height/2,width,height)
        fun centered(v:View,y:Int,width:Int,height:Int=width) = centerAt(v,center,y,width,height)
        val baseline=h-max(u(55),cutoutBottom+u(27))
        val shutterY=baseline-u(96)
        val frameTop=max(cutoutTop+u(56),(h*.145).roundToInt())
        val standardH=(w*4f/3f).roundToInt()
        val room=(h-frameTop-u(123)).coerceAtLeast(u(195))
        val ratioH=when { currentMode==Mode.VIDEO -> (w*16f/9f).roundToInt(); ratio==Ratio.WIDE -> (w*16f/9f).roundToInt(); ratio==Ratio.SQUARE -> w; ratio==Ratio.STANDARD -> standardH; else -> (w*nativeFrame).roundToInt() }
        val ph=min(room,ratioH)
        val pw=if(ph==ratioH) w else (w*ph.toFloat()/ratioH).roundToInt()
        val pfTop= if(ratio==Ratio.SQUARE && currentMode!=Mode.VIDEO) frameTop+(standardH-ph).coerceAtLeast(0)/2 else frameTop
        val expanded=currentMode==Mode.VIDEO || ratio==Ratio.WIDE || (ratio==Ratio.NATIVE && nativeFrame>1.55f)
        val realTop = if(expanded) max(cutoutTop+u(27),pfTop-u(38)) else pfTop
        val realHeight = if(expanded) min(ratioH, h-realTop-u(115)) else ph
        val realWidth = if(expanded) min(w, (w*realHeight.toFloat()/ratioH).roundToInt()) else pw
        place(preview,(w-realWidth)/2,realTop,realWidth,realHeight)
        place(framing,(w-realWidth)/2,realTop,realWidth,realHeight)
        centered(hint,realTop+realHeight/2,min(w-u(30),u(350)),u(78))
        centered(info,max(cutoutTop+u(24),realTop-u(35)),u(84),u(31))
        centerAt(quickFlash,center-u(21),realTop-u(35),u(38))
        centerAt(quickGrid,center+u(21),realTop-u(35),u(38))
        centerAt(editShortcuts,u(60),max(cutoutTop+u(23),u(27)),u(50),u(29))
        centered(shutter,shutterY,u(79))
        val edge=(w*.143).roundToInt()
        centerAt(exposure,edge,shutterY,u(50)); centerAt(controls,w-edge,shutterY,u(50))
        centerAt(gallery,edge,baseline,u(48)); centerAt(flip,w-edge,baseline,u(50))
        centered(bar,baseline,min(u(225),w-2*edge-u(54)),u(47))
        val zy=min(realTop+realHeight-u(33),shutterY-u(87))
        centerAt(zoomRow,center+u(21),zy,u(168),u(37))
        val sh = min(u(362),h/2)
        place(sheet,u(9),h-sh-max(cutoutBottom,u(10)),w-u(18),sh)
    }
    private fun setupCamera() {
        if (!allowed(Manifest.permission.CAMERA) || binding || isDestroyed) return
        binding=true; setHint("Starting camera…")
        val future=ProcessCameraProvider.getInstance(this)
        future.addListener({
            if(isDestroyed) return@addListener
            binding=false
            try {
                provider=future.get(); bindCamera()
                val ext=ExtensionsManager.getInstanceAsync(this,provider!!)
                ext.addListener({ if(!isDestroyed){ extensions=runCatching{ext.get()}.getOrNull(); refresh() } },main)
            } catch(e:Exception){ failedCamera(e) }
        },main)
    }
    private fun baseSelector()=CameraSelector.Builder().requireLensFacing(lens).build()
    private fun bokehSupported()=runCatching { extensions?.isExtensionAvailable(baseSelector(),ExtensionMode.BOKEH)==true }.getOrDefault(false)
    private fun alternateAvailable()=runCatching{ provider?.hasCamera(if(lens==CameraSelector.LENS_FACING_BACK) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA)==true }.getOrDefault(false)
    private fun bindCamera() {
        val p=provider ?: return
        if(binding || isDestroyed) return
        binding=true
        camera?.cameraInfo?.zoomState?.removeObservers(this)
        camera?.cameraControl?.enableTorch(false)
        camera=null; photo=null; video=null
        p.unbindAll()
        framing.clear()
        preview.setRenderEffectCompat(if(currentMode==Mode.VIDEO) PhotoStyle.ORIGINAL else captureStore.style)
        setHint("Starting camera…"); refresh()
        try {
            if(!p.hasCamera(baseSelector())) {
                lens=if(lens==CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                check(p.hasCamera(baseSelector()))
            }
            val base=baseSelector()
            if(currentMode==Mode.PORTRAIT&&!bokehSupported()) currentMode=Mode.PHOTO
            val selector=if(currentMode==Mode.PORTRAIT) extensions!!.getExtensionEnabledCameraSelector(base,ExtensionMode.BOKEH) else base
            val rotation=preview.display?.rotation ?: Surface.ROTATION_0
            val aspect=if(currentMode==Mode.VIDEO||ratio==Ratio.WIDE) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
            val preferred=AspectRatioStrategy(aspect,AspectRatioStrategy.FALLBACK_RULE_AUTO)
            val pv=Preview.Builder().setTargetRotation(rotation).setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(preferred).build()).build()
            pv.setSurfaceProvider(preview.surfaceProvider)
            if(currentMode==Mode.VIDEO){
                var last:Exception?=null
                val choices=QualitySelector.fromOrderedList(listOf(Quality.UHD,Quality.FHD,Quality.HD,Quality.SD),FallbackStrategy.lowerQualityThan(Quality.SD))
                try {
                    video=VideoCapture.withOutput(Recorder.Builder().setQualitySelector(choices).build())
                    camera=p.bindToLifecycle(this,selector,pv,video)
                } catch(e:Exception) { last=e }
                if(camera==null){ p.unbindAll(); try {
                    video=VideoCapture.withOutput(Recorder.Builder().build())
                    camera=p.bindToLifecycle(this,selector,pv,video)
                } catch(e:Exception) { throw last ?: e } }
            } else {
                fun chooseResolution(forceHigh:Boolean): ResolutionSelector {
                    val choice=ResolutionSelector.Builder().setAspectRatioStrategy(preferred).setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    if(forceHigh) choice.setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                    if(ratio==Ratio.NATIVE) choice.setResolutionFilter { sizes, _ -> sizes.sortedByDescending { it.width.toLong()*it.height } }
                    return choice.build()
                }
                fun buildPhoto(forceHigh:Boolean) = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(100).setTargetRotation(rotation)
                    .setResolutionSelector(chooseResolution(forceHigh)).build()
                photo=buildPhoto(true)
                try { camera=p.bindToLifecycle(this,selector,pv,photo) }
                catch(e:IllegalArgumentException) { p.unbindAll(); photo=buildPhoto(false); camera=p.bindToLifecycle(this,selector,pv,photo) }
                photo?.flashMode=if(camera?.cameraInfo?.hasFlashUnit()==true) flash else ImageCapture.FLASH_MODE_OFF
                updateCaptureOrientation()
                photo?.resolutionInfo?.resolution?.let { sz -> nativeFrame=max(sz.width,sz.height).toFloat()/min(sz.width,sz.height) }
            }
            currentZoom=camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
            camera?.cameraInfo?.zoomState?.observe(this) { currentZoom=it.zoomRatio; updateZoom() }
            setHint("")
        } catch (e:Exception){ failedCamera(e) }
        finally { binding=false; arrange(true); refresh() }
    }
    private fun updateCaptureOrientation() {
        photo?.targetRotation=physicalRotation
        ratio.value?.let { r ->
            val sideways=physicalRotation==Surface.ROTATION_90||physicalRotation==Surface.ROTATION_270
            photo?.setCropAspectRatio(if(sideways) Rational(r.denominator,r.numerator) else r)
        }
    }
    private fun failedCamera(e:Exception) {
        Log.e("icam","Unable to start camera",e)
        binding=false
        setHint("Camera unavailable. Tap to retry.",true)
        refresh()
    }
    private fun flipCamera() {
        if(taking||ticks>0||recording!=null||stopping||!alternateAvailable()) return
        lens=if(lens==CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        bindCamera()
    }
    private fun modes()=if(bokehSupported()) Mode.values().toList() else listOf(Mode.VIDEO,Mode.PHOTO)
    private fun switchTo(m:Mode) {
        if(taking||ticks>0||recording!=null||stopping||binding||m==currentMode) return
        currentMode=m; showControls(false); bindCamera(); arrange(true); refresh()
    }
    private val swipeBar by lazy { GestureDetector(this,object:GestureDetector.SimpleOnGestureListener(){
        override fun onDown(e:MotionEvent)=true
        override fun onFling(e1: MotionEvent?,e2:MotionEvent,vx:Float,vy:Float):Boolean {
            if(e1==null) return false
            val x=e2.x-e1.x; val y=e2.y-e1.y
            if(abs(x)>dp(25) && abs(x)>abs(y)*1.2f) { swipeMode(x); return true }
            return false
        }
    }) }
    private fun swipeMode(dx:Float) {
        val list=modes(); val i=list.indexOf(currentMode)+if(dx<0) 1 else -1
        list.getOrNull(i)?.let(::switchTo)
    }
    private fun installGestures() {
        var startX=0f; var startY=0f; var multi=false; var held=false; var expStart:Int?=null
        val hold=Runnable { if(!multi&&expStart==null){ held=true; focus(startX,startY,true) } }
        val scale=ScaleGestureDetector(this,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
            override fun onScale(d:ScaleGestureDetector):Boolean { zoom(currentZoom*d.scaleFactor); return true }
        })
        preview.setOnTouchListener { _,ev ->
            scale.onTouchEvent(ev)
            when(ev.actionMasked){
                MotionEvent.ACTION_DOWN -> {
                    startX=ev.x; startY=ev.y; multi=false; held=false
                    expStart=if(framing.isExposureTarget(startX,startY)) camera?.cameraInfo?.exposureState?.exposureCompensationIndex else null
                    ui.removeCallbacks(hold); if(expStart==null) ui.postDelayed(hold,440)
                }
                MotionEvent.ACTION_POINTER_DOWN -> { multi=true; ui.removeCallbacks(hold) }
                MotionEvent.ACTION_MOVE -> {
                    if(abs(ev.x-startX)>dp(10)||abs(ev.y-startY)>dp(10)) ui.removeCallbacks(hold)
                    if(!multi) expStart?.let { old ->
                        camera?.let { cam ->
                            val r=cam.cameraInfo.exposureState.exposureCompensationRange
                            val index=(old+((startY-ev.y)/dp(13)).roundToInt()).coerceIn(r.lower,r.upper)
                            if(index!=cam.cameraInfo.exposureState.exposureCompensationIndex) cam.cameraControl.setExposureCompensationIndex(index)
                            framing.holdVisible()
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> ui.removeCallbacks(hold)
                MotionEvent.ACTION_UP -> { ui.removeCallbacks(hold); if(!multi&&!held&&expStart==null){
                    val dx=ev.x-startX; val dy=ev.y-startY
                    if(abs(dx)>dp(40)&&abs(dx)>abs(dy)*1.2f) swipeMode(dx)
                    else if(abs(dy)>dp(48)&&abs(dy)>abs(dx)*1.2f) showControls(dy<0)
                    else if(abs(dx)<dp(16)&&abs(dy)<dp(16)) { preview.performClick(); focus(ev.x,ev.y) }
                } }
            }
            true
        }
    }
    private fun focus(x:Float,y:Float,hold:Boolean=false) {
        val cam=camera?:return
        val point=preview.meteringPointFactory.createPoint(x,y)
        val action=FocusMeteringAction.Builder(point,FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).apply {
            if(hold) disableAutoCancel() else setAutoCancelDuration(4,TimeUnit.SECONDS)
        }.build()
        if(cam.cameraInfo.isFocusMeteringSupported(action)) {
            framing.focus(x,y,hold,cam.cameraInfo.exposureState.isExposureCompensationSupported); cam.cameraControl.startFocusAndMetering(action)
        }
    }
    private fun zoom(value:Float) {
        val c=camera?:return; val zs=c.cameraInfo.zoomState.value?:return
        c.cameraControl.setZoomRatio(value.coerceIn(zs.minZoomRatio,zs.maxZoomRatio))
    }
    private fun zoomText(value:Float) = if(abs(value-value.roundToInt())<.045f) "${value.roundToInt()}×" else String.format(Locale.US,"%.1f×", value)
    private fun updateZoom() {
        zoomRow.removeAllViews()
        val state=camera?.cameraInfo?.zoomState?.value
        if(state==null){ zoomRow.visibility=View.INVISIBLE; return }
        zoomRow.visibility=if(opened) View.INVISIBLE else View.VISIBLE
        val one=1f.coerceIn(state.minZoomRatio,state.maxZoomRatio)
        val presets=listOf(state.minZoomRatio.takeIf { it<.94f },one,2f.takeIf { state.maxZoomRatio>=it },5f.takeIf { state.maxZoomRatio>=it })
        val selected=presets.filterNotNull().minByOrNull { abs(it-currentZoom) }
        presets.forEach { n ->
            if(n==null){ zoomRow.addView(View(this),LinearLayout.LayoutParams(0,dp(34),1f)); return@forEach }
            val chosen=n==selected
            val text=if(chosen) zoomText(currentZoom) else zoomText(n).dropLast(1).removePrefix("0")
            val t=label(text,if(chosen) 12f else 11f,if(chosen) GOLD else WHITE)
            t.contentDescription="Zoom ${zoomText(n)}"; t.isSelected=chosen
            if(chosen) t.background=pill(0xBB383530.toInt(),dp(20).toFloat(),0x38FFFFFF)
            val lp=LinearLayout.LayoutParams(0,dp(34),1f).apply { marginStart=dp(1); marginEnd=dp(1) }
            zoomRow.addView(t,lp)
            t.setOnClickListener { zoom(n) }
            t.setOnLongClickListener { zoomDialog(); true }
        }
    }
    private fun refresh() {
        if(!::shutter.isInitialized) return
        val active=recording!=null
        val busy=taking||stopping||ticks>0||binding
        val canCapture=if(currentMode==Mode.VIDEO) video!=null else photo!=null
        shutter.isEnabled=(canCapture&&!busy)||active||ticks>0
        shutter.video=currentMode==Mode.VIDEO; shutter.recording=active
        shutter.contentDescription=when { active -> "Stop recording"; ticks>0 -> "Cancel timer"; currentMode==Mode.VIDEO -> "Record video"; else -> "Take photo" }
        flip.isEnabled=!busy&&!active&&alternateAvailable()
        gallery.isEnabled=!busy&&!active; gallery.alpha=if(active) .45f else 1f
        controls.isEnabled=!busy&&!active
        exposure.isEnabled=camera?.cameraInfo?.exposureState?.isExposureCompensationSupported==true&&!active
        quickFlash.isEnabled=camera?.cameraInfo?.hasFlashUnit()==true&&!active&&!busy
        val torch=camera?.cameraInfo?.torchState?.value==TorchState.ON
        quickFlash.crossed=if(currentMode==Mode.VIDEO) !torch else flash==ImageCapture.FLASH_MODE_OFF
        quickFlash.tint=if((currentMode==Mode.VIDEO&&torch)||(currentMode!=Mode.VIDEO&&flash==ImageCapture.FLASH_MODE_ON)) GOLD else WHITE
        quickFlash.contentDescription=if(currentMode==Mode.VIDEO) "Torch ${if(torch) "On" else "Off"}" else "Flash ${flashLabel()}"
        val settings=getPreferences(0)
        quickFlash.visibility=if(active||!settings.getBoolean("quickFlash",true)) View.INVISIBLE else View.VISIBLE
        quickGrid.visibility=if(active||!settings.getBoolean("quickGrid",true)) View.INVISIBLE else View.VISIBLE
        val modeVisibility=if(opened) View.INVISIBLE else View.VISIBLE
        for(item in listOf(shutter,flip,controls,exposure,gallery,bar)) item.visibility=modeVisibility
        quickGrid.tint=if(gridOn) GOLD else WHITE
        quickGrid.contentDescription="Grid ${if(gridOn) "On" else "Off"}"
        info.visibility=if(active||ticks>0) View.VISIBLE else View.INVISIBLE
        if(ticks>0) info.text=ticks.toString()
        bar.removeAllViews()
        val list=modes()
        val activeIndex=list.indexOf(currentMode)
        val slots=listOf(list.getOrNull(activeIndex-1),currentMode,list.getOrNull(activeIndex+1))
        slots.forEach { m ->
            if(m==null) { bar.addView(View(this),LinearLayout.LayoutParams(0,dp(40),1f)); return@forEach }
            val t=label(m.label,if(m==Mode.PORTRAIT) 9f else 11f,if(m==currentMode) GOLD else WHITE)
            t.letterSpacing=.045f; t.isSelected=m==currentMode; t.isEnabled=!active&&!busy
            if(m==currentMode) t.background=pill(0xA1615D48.toInt(),dp(28).toFloat(),0x38FFFFFF)
            bar.addView(t,LinearLayout.LayoutParams(0,dp(40),if(m==currentMode) 1.23f else 1f))
            t.setOnTouchListener { _,e -> val handled=swipeBar.onTouchEvent(e); handled&&e.actionMasked==MotionEvent.ACTION_UP }
            t.setOnClickListener { switchTo(m) }
        }
        if(active) bar.alpha=.54f else bar.alpha=1f
        updateZoom()
    }
    private fun flashLabel()=when (flash){ImageCapture.FLASH_MODE_ON->"On";ImageCapture.FLASH_MODE_OFF->"Off";else->"Auto"}
    private fun toggleFlash() {
        val c=camera ?: return
        if(!c.cameraInfo.hasFlashUnit()){msg("No flash on this camera");return}
        if(currentMode==Mode.VIDEO) {
            val was=c.cameraInfo.torchState.value==TorchState.ON
            val task=c.cameraControl.enableTorch(!was)
            task.addListener({ runCatching{task.get()}.onFailure { msg("Unable to change the torch") }; refresh(); if(opened) fillSheet() },main)
        } else {
            flash=when(flash){ImageCapture.FLASH_MODE_AUTO->ImageCapture.FLASH_MODE_ON;ImageCapture.FLASH_MODE_ON->ImageCapture.FLASH_MODE_OFF;else->ImageCapture.FLASH_MODE_AUTO}
            photo?.flashMode=flash; refresh(); if(opened) fillSheet()
        }
    }
    private fun showControls(open:Boolean) {
        if(open&&(ticks>0||taking||recording!=null||stopping)) return
        opened=open; glass.visibility=if(open) View.VISIBLE else View.GONE; sheet.visibility=glass.visibility; editShortcuts.visibility=glass.visibility
        if(open) fillSheet()
        refresh()
    }
    private data class Control(val label:String,val glyph:String,val value:String="",val click:()->Unit)
    private fun fillSheet() {
        sheet.removeAllViews()
        val handle=View(this).apply { background=pill(0xA0FFFFFF.toInt(),dp(3).toFloat()); contentDescription="Close controls"; setOnClickListener { showControls(false) } }
        sheet.addView(handle,LinearLayout.LayoutParams(dp(36),dp(4)).apply{gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(11);bottomMargin=dp(14)})
        val v=currentMode==Mode.VIDEO
        val list=if(v) listOf(
            Control("TORCH","flash",if(camera?.cameraInfo?.torchState?.value==TorchState.ON) "On" else "Off",::toggleFlash),
            Control("EXPOSURE","exposure","",::exposureDialog),
            Control("GRID","grid",if(gridOn) "On" else "Off",::toggleGrid),
            Control("AUDIO","sound",if(allowed(Manifest.permission.RECORD_AUDIO)) "On" else "Optional") { msg("Microphone permission is offered when recording starts") },
            Control("ZOOM","ratio",zoomText(currentZoom),::zoomDialog),
            Control("CLOSE","close") { showControls(false) }
        ) else listOf(
            Control("FLASH","flash",flashLabel(),::toggleFlash),
            if(bokehSupported()) Control("DEPTH","depth",if(currentMode==Mode.PORTRAIT) "On" else "Off") { switchTo(if(currentMode==Mode.PORTRAIT) Mode.PHOTO else Mode.PORTRAIT) }
            else Control("FOCUS","focus") { showControls(false); focus(preview.width/2f,preview.height/2f) },
            Control("ZOOM","ratio",zoomText(currentZoom),::zoomDialog),
            Control("TIMER","timer",if(countdown==0) "Off" else "${countdown}s",::timerDialog),
            Control("EXPOSURE","exposure","",::exposureDialog),
            Control("STYLES","styles",captureStore.style.label,::stylesDialog),
            Control("ASPECT","ratio",ratio.label,::ratioDialog),
            Control("GRID","grid",if(gridOn) "On" else "Off",::toggleGrid),
            Control("FORMAT","photo","JPEG") {
                val res=photo?.resolutionInfo?.resolution
                msg(if(res==null) "JPEG quality 100" else "JPEG quality 100 · ${res.width} × ${res.height} camera stream")
            }
        )
        list.chunked(3).forEach { values ->
            val row=LinearLayout(this).apply{gravity=Gravity.CENTER;orientation=LinearLayout.HORIZONTAL}
            sheet.addView(row,LinearLayout.LayoutParams(-1,0,1f))
            values.forEach { item ->
                val cell=LinearLayout(this).apply{gravity=Gravity.CENTER; orientation=LinearLayout.VERTICAL; contentDescription="${item.label} ${item.value}".trim(); setOnClickListener{item.click()}}
                row.addView(cell,LinearLayout.LayoutParams(0,-1,1f))
                cell.addView(Glyph(this,item.glyph,"",true).apply { importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO },LinearLayout.LayoutParams(dp(49),dp(49)))
                cell.addView(label(item.label,10f).apply{letterSpacing=.09f;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(-1,dp(16)))
                if(item.value.isNotEmpty()) cell.addView(label(item.value,9f,0xFFC9C9C6.toInt()).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(-1,dp(13)))
            }
        }
    }
    private fun toggleGrid() { gridOn=!gridOn; framing.grid=gridOn; refresh(); if(opened) fillSheet() }
    private fun editShortcutsDialog() {
        val settings=getPreferences(0)
        val keys=arrayOf("quickFlash","quickGrid")
        android.app.AlertDialog.Builder(this).setTitle("Quick controls")
            .setMultiChoiceItems(arrayOf("Flash / Torch","Grid"),BooleanArray(keys.size){settings.getBoolean(keys[it],true)}) { _, index, value ->
                settings.edit().putBoolean(keys[index],value).apply()
            }.setPositiveButton("Done") { _,_ -> showControls(false) }.show()
    }
    private fun pick(title:String,values:Array<String>,current:Int,chosen:(Int)->Unit) {
        android.app.AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(values,current) { dialog,index -> dialog.dismiss(); chosen(index) }.setNegativeButton("Cancel",null).show()
    }
    private fun timerDialog() {
        val values=listOf(0,3,5,10)
        pick("Timer",arrayOf("Off","3 seconds","5 seconds","10 seconds"),values.indexOf(countdown)) { countdown=values[it]; fillSheet() }
    }
    private fun ratioDialog() {
        val r=Ratio.values()
        pick("Aspect ratio",r.map{it.label}.toTypedArray(),ratio.ordinal) { i -> ratio=r[i]; bindCamera(); fillSheet() }
    }
    private fun stylesDialog() {
        val list=PhotoStyle.values()
        pick("Photo styles",list.map{it.label}.toTypedArray(),captureStore.style.ordinal) { i ->
            captureStore.style=list[i]; preview.setRenderEffectCompat(captureStore.style); fillSheet()
        }
    }
    private fun exposureDialog() {
        val c=camera?:return
        val state=c.cameraInfo.exposureState
        if(!state.isExposureCompensationSupported) { msg("Exposure adjustment unavailable on this camera"); return }
        val range=state.exposureCompensationRange
        slider("Exposure",range.upper-range.lower,state.exposureCompensationIndex-range.lower,
            { String.format(Locale.US,"%+.1f EV",(it+range.lower)*state.exposureCompensationStep.toFloat()) },
            { c.cameraControl.setExposureCompensationIndex(it+range.lower) })
    }
    private fun zoomDialog() {
        val z=camera?.cameraInfo?.zoomState?.value?:return
        val low=z.minZoomRatio; val max=z.maxZoomRatio
        if(max-low<.05f) { msg("Zoom unavailable on this camera");return }
        slider("Zoom",100,(100*(currentZoom-low)/(max-low)).roundToInt(),{zoomText(low+(max-low)*it/100f)},{zoom(low+(max-low)*it/100f)})
    }
    private fun slider(title:String,max:Int,initial:Int,format:(Int)->String,apply:(Int)->Unit) {
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(20),dp(14),dp(20),dp(6)) }
        val text=label(format(initial),15f); box.addView(text,LinearLayout.LayoutParams(-1,dp(29)))
        val seek=SeekBar(this).apply { this.max=max; progress=initial }
        box.addView(seek,LinearLayout.LayoutParams(-1,dp(45)))
        seek.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(v:SeekBar,p:Int,fromUser:Boolean) { text.text=format(p); if(fromUser) apply(p) }
            override fun onStartTrackingTouch(v:SeekBar) {}
            override fun onStopTrackingTouch(v:SeekBar) {}
        })
        android.app.AlertDialog.Builder(this).setTitle(title).setView(box).setPositiveButton("Done",null).setOnDismissListener{if(opened) fillSheet()}.show()
    }
    private fun pressShutter() {
        if(ticks>0){ticks=0;refresh();return}
        if(taking||stopping||binding) return
        if(recording!=null){stopRecording();return}
        if(opened) showControls(false)
        if(Build.VERSION.SDK_INT<=28 && !allowed(Manifest.permission.WRITE_EXTERNAL_STORAGE) && !getPreferences(0).getBoolean("asked_storage",false)) {
            getPreferences(0).edit().putBoolean("asked_storage",true).apply()
            storagePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        if(currentMode==Mode.VIDEO) {
            if(video==null) return
            if(allowed(Manifest.permission.RECORD_AUDIO)||getPreferences(0).getBoolean("asked_audio",false)) beginRecording()
            else { getPreferences(0).edit().putBoolean("asked_audio",true).apply(); audioPerm.launch(Manifest.permission.RECORD_AUDIO) }
        } else if(countdown==0) takePhoto() else {
            ticks=countdown; info.setTextColor(GOLD); refresh(); ui.removeCallbacks(tick); ui.postDelayed(tick,1000)
        }
    }
    private val tick = object:Runnable {
        override fun run() { if(ticks<=0) return; ticks--; refresh(); if(ticks==0) takePhoto() else ui.postDelayed(this,1000) }
    }
    private fun takePhoto() {
        val capture=photo?:return
        if(taking||isDestroyed) return
        val temp=runCatching{File.createTempFile("capture_",".jpg",cacheDir)}.getOrElse{msg("Can't create photo file");return}
        taking=true; refresh()
        val style=captureStore.style
        val metadata=ImageCapture.Metadata().apply { isReversedHorizontal = lens==CameraSelector.LENS_FACING_FRONT }
        val out=ImageCapture.OutputFileOptions.Builder(temp).setMetadata(metadata).build()
        capture.takePicture(out,main,object:ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result:ImageCapture.OutputFileResults) {
                val veil=View(this@CameraActivity).apply { setBackgroundColor(0xBB080808.toInt()) }
                if(!isDestroyed) { root.addView(veil,FrameLayout.LayoutParams(-1,-1)); veil.animate().alpha(0f).setDuration(155).withEndAction {root.removeView(veil)}.start() }
                store(temp,false,style)
            }
            override fun onError(e:ImageCaptureException) { temp.delete(); taking=false; refresh(); Log.e("icam","Photo capture failed",e); msg("Photo couldn't be captured") }
        })
    }
    @android.annotation.SuppressLint("MissingPermission")
    private fun beginRecording() {
        val useCase=video?:return
        if(recording!=null||stopping||isDestroyed) return
        val f=runCatching{File.createTempFile("capture_",".mp4",cacheDir)}.getOrElse{msg("Can't create video file");return}
        useCase.targetRotation=physicalRotation
        val output=FileOutputOptions.Builder(f).build()
        try {
            var next=useCase.output.prepareRecording(this,output)
            if(allowed(Manifest.permission.RECORD_AUDIO)) next=next.withAudioEnabled()
            recordedNanos=0L
            info.text="•••"; info.setTextColor(0xFFFF725D.toInt())
            recording=next.start(main) { event ->
                when(event) {
                    is VideoRecordEvent.Status -> {
                        if(!stopping) {
                            recordedNanos=event.recordingStats.recordedDurationNanos
                            if(event.recordingStats.numBytesRecorded>0) {
                                val seconds=recordedNanos/1_000_000_000L
                                info.text=String.format(Locale.US,"%02d:%02d",seconds/60,seconds%60)
                            }
                        }
                    }
                    is VideoRecordEvent.Finalize -> {
                        recording=null; stopping=false; refresh()
                        if(!event.hasError() || (event.error==VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE && f.length()>512L)) store(f,true,PhotoStyle.ORIGINAL)
                        else { f.delete(); Log.e("icam","Video error ${event.error}",event.cause); msg(if(event.error==VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA) "No video saved. Wait for the timer before stopping." else "Video couldn't be saved") }
                    }
                }
            }
            refresh()
        } catch(e:Exception){ f.delete(); Log.e("icam","Video start failed",e); msg("Video couldn't start") }
    }
    private fun stopRecording() {
        val r=recording?:return
        if(stopping) return
        stopping=true; info.text="Saving"; r.stop(); refresh()
    }
    private fun store(file:File,isVideo:Boolean,style:PhotoStyle) {
        io.execute {
            val result=runCatching { captureStore.save(file,isVideo,style) }
            file.delete()
            runOnUiThread {
                if(!isVideo) taking=false
                if(isDestroyed) return@runOnUiThread
                info.setTextColor(WHITE); refresh(); updateThumbnail()
                result.onFailure { Log.e("icam","Saving failed",it); msg("Capture couldn't be saved") }
                result.onSuccess {
                    if(it.plainFallback) msg("Saved original. Not enough memory to apply the style at full resolution.")
                    else if(!it.publicFile) msg("Saved in Recent captures")
                }
            }
        }
    }
    private fun updateThumbnail() {
        val item=captureStore.items().firstOrNull() ?: return
        io.execute {
            val small=runCatching { captureStore.bitmap(item,dp(64)) }.getOrNull()
            runOnUiThread { if(!isDestroyed) thumb.setImageBitmap(small) }
        }
    }
    private fun openViewer() {
        val items=captureStore.items()
        if(items.isEmpty()) { msg("No captures yet");return }
        showControls(false)
        closeViewer()
        val panel=GalleryView(this,captureStore,items,{closeViewer()})
        viewer=panel
        root.addView(panel,FrameLayout.LayoutParams(-1,-1))
    }
    private fun closeViewer() { val v=viewer?:return; (v as? GalleryView)?.release(); root.removeView(v); viewer=null }
    override fun onKeyDown(keyCode:Int,event:KeyEvent?):Boolean {
        if(viewer==null && (keyCode==KeyEvent.KEYCODE_VOLUME_UP||keyCode==KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if(event?.repeatCount==0) pressShutter()
            return true
        }
        return super.onKeyDown(keyCode,event)
    }
}
