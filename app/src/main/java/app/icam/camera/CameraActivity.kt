package app.icam.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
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

@OptIn(ExperimentalCamera2Interop::class)
class CameraActivity : ComponentActivity() {
    private enum class Mode(val label: String) { VIDEO("VIDEO"), PHOTO("PHOTO"), PORTRAIT("PORTRAIT"), NIGHT("NIGHT"), PANO("PANO"), DOCS("DOCS"), PRO("PRO") }
    private enum class Ratio(val label:String, val value:Rational?) {
        NATIVE("Native",null), STANDARD("4:3", Rational(3,4)), SQUARE("1:1", Rational(1,1)), WIDE("16:9",Rational(9,16)), UPRIGHT_WIDE("16:9 landscape · Phone upright", Rational(16,9))
    }
    private lateinit var root: FrameLayout
    private lateinit var preview: PreviewView
    private lateinit var framing: FramingOverlay
    private lateinit var horizon: HorizonView
    private lateinit var peaking: FocusPeaking
    private lateinit var focusLockLabel: TextView
    private var holdGeneration=0
    private var exposureLocked=false
    private var confirmedLock=false
    private var levelEnabled=false
    private var sensorsActive=false
    private lateinit var mask: View
    private lateinit var bar: ModeStrip
    private lateinit var transitionCover: ImageView
    private lateinit var zoomRow: ZoomStrip
    private lateinit var lowerScrim: View
    private lateinit var zoomDial: ZoomDial
    private var liveGlass:LiveCameraGlass?=null
    private var zoomVisible=false
    private var zoomPresets = emptyList<Float>()
    private var zoomSelected: Float? = null
    private var dialStart = 1f
    private var dialHaptics = emptyList<Float>()
    private var dialLabels = emptyList<Float>()
    private var dialValue: Float? = null
    private var dialFramePending = false
    private var zoomHaptics = true
    private val dialFrame = Runnable { dialFramePending = false; dialValue?.let(::zoom) }
    private var burst: BurstSession? = null
    private class BurstSession(val id:String,val capture:ImageCapture,val style:PhotoStyle,val mirrored:Boolean) {
        var held = true
        var count = 0
        var error = false
        var styleFallback = false
    }
    private val burstHold = HoldGesture(::canBurst, { startBurst() }, finish = ::releaseBurst)
    private lateinit var info: TextView
    private lateinit var burstCounter: TextView
    private lateinit var videoSettings: TextView
    private lateinit var panoGuide: TextView
    private lateinit var panoDone: TextView
    private lateinit var panoCancel: TextView
    private lateinit var hint: TextView
    private lateinit var shutter: Glyph
    private lateinit var flip: Glyph
    private lateinit var controls: Glyph
    private lateinit var exposure: Glyph
    private lateinit var quickFlash: Glyph
    private lateinit var quickGrid: Glyph
    private lateinit var editShortcuts: TextView
    private lateinit var settingsButton: Glyph
    private lateinit var gallery: FrameLayout
    private lateinit var thumb: ImageView
    private lateinit var sheet: FrostedControls
    private lateinit var glass: View
    private var lastLayoutW = 0
    private var lastLayoutH = 0
    private var cutoutTop = 0
    private var cutoutBottom = 0
    private var currentMode = Mode.PHOTO
    private var outgoing: Bitmap? = null
    private var transitionToken=0
    private var coverFading=false
    private var preferOemPortrait=false
    private var portraitStrength=32
    private class ReviewSession(val source:File,val style:PhotoStyle,var strength:Int,val view:PortraitReview) {
        var draft:LocalPortrait.Draft?=null
        var pending=false
        var saving=false
        var note="Move the slider to compare the background."
    }
    private var review:ReviewSession?=null
    private var sceneryAccessibility=ArrayList<Pair<View,Int>>()
    private var portraitUsingNative=false
    private val localRenderer=lazy { LocalPortrait(applicationContext) }
    private val portraitRenderer by localRenderer
    private val disabledExtensions = mutableSetOf<Pair<Int,Int>>()
    private val videoCache = mutableMapOf<String,List<VideoChoice>>()
    private val disabledVideo = mutableSetOf<Pair<String,VideoChoice>>()
    private var videoQuality: Quality? = null
    private var negotiatedQuality: Quality? = null
    private var videoQualities:Map<Quality,android.util.Size> = emptyMap()
    private var videoRate=VideoRate.AVAILABLE
    private var recheck60=false
    private var unsupportedDialog:android.app.AlertDialog?=null
    companion object {
        private val exportExecutor=Executors.newSingleThreadExecutor()
        private val exportRunning=java.util.concurrent.atomic.AtomicBoolean(false)
    }
    private var activeVideo: VideoChoice? = null
    private var cameraId: String? = null
    private var panoAvailable = false
    private var panoFov: Double? = null
    private var pano: Panorama? = null
    private class DocSession(val view:DocumentReview) {
        var bitmap:Bitmap?=null
        var adding=false
    }
    private var docReview:DocSession?=null
    private val docPages=mutableListOf<File>()
    private var stagedPdf:File?=null
    private var docWriting=false
    private var panoCount = 0 // UI state; Panorama itself is confined to io.
    private var proCaps = ProCaps()
    private var pro = ProSettings()
    private var peakingEnabled=false
    private var rawPair = false
    private val rawUnavailable = mutableSetOf<String>()
    private var applyingPro = false
    private var proNeedsConfirmation = false
    @Volatile private var bindingGeneration = 0
    @Volatile private var automaticExposure: Pair<Int,Long>? = null
    private var manualReference: Pair<Int,Long>? = null
    private var ratio = Ratio.NATIVE
    private var nativeFrame = 4f/3f
    private val uprightWide get() = ratio==Ratio.UPRIGHT_WIDE && currentMode in listOf(Mode.PHOTO,Mode.VIDEO)
    private val aspectValues get() = when(currentMode) {
        Mode.VIDEO, Mode.PHOTO -> Ratio.entries
        Mode.PRO -> if(rawPair) listOf(Ratio.NATIVE) else Ratio.entries.dropLast(1)
        Mode.PORTRAIT, Mode.NIGHT -> Ratio.entries.dropLast(1)
        else -> listOf(Ratio.NATIVE)
    }
    private val effectiveRatio get() = ratio.takeIf { it in aspectValues } ?: Ratio.NATIVE
    private val framingAspect get(): Rational = effectiveRatio.value ?: when(currentMode) {
        Mode.VIDEO -> video?.resolutionInfo?.resolution?.let { Rational(min(it.width,it.height),max(it.width,it.height)) } ?: Rational(9,16)
        Mode.DOCS, Mode.PANO -> Rational(3,4)
        else -> Rational(10000,(10000*nativeFrame).roundToInt())
    }
    private val dockFourThreeZoom get() = currentMode in listOf(Mode.PHOTO,Mode.PORTRAIT) &&
        abs(framingAspect.toFloat()-.75f)<.002f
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
    private val pdfTarget=registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri -> writeDocumentTarget(uri) }
    private val main by lazy { ContextCompat.getMainExecutor(this) }

    override fun attachBaseContext(base:android.content.Context) = super.attachBaseContext(base.cameraLocaleContext())

    override fun onCreate(state:Bundle?) {
        if(camTheme==CamTheme.WHITE) setTheme(R.style.AppThemeLight)
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window,false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideBars()
        preferOemPortrait=getPreferences(0).getBoolean("oemPortrait",false)
        levelEnabled=getPreferences(0).getBoolean("horizonLevel",false)
        zoomHaptics=getPreferences(0).getBoolean("zoomHaptics",true)
        portraitStrength=getPreferences(0).getInt("portraitStrength",32).coerceIn(0,100)
        gridOn=camPrefs().getBoolean("gridEnabled",false)
        peakingEnabled=camPrefs().getBoolean("peaking",false)
        val remembered=camPrefs().getBoolean("rememberCamera",false)
        ratio=(state?.getString("ratio") ?: camPrefs().getString("lastRatio",null).takeIf { remembered })
            ?.let { value -> Ratio.entries.firstOrNull { it.name==value } } ?: Ratio.NATIVE
        val fromShortcut=shortcutMode(intent)
        currentMode=(state?.getString("mode") ?: fromShortcut?.name ?: camPrefs().getString("lastMode",null).takeIf { remembered })
            ?.let { value -> Mode.entries.firstOrNull { it.name==value } } ?: Mode.PHOTO
        createUi()
        framing.grid=gridOn
        preview.previewStreamState.observe(this) { state ->
            if(state==PreviewView.StreamState.STREAMING&&outgoing!=null) {
                val token=transitionToken
                ui.postDelayed({ if(token==transitionToken) fadePreviewCover() },85)
            }
        }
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
                    docReview != null -> closeDocReview()
                    docWriting -> Unit
                    docPages.isNotEmpty() -> confirmDiscardDocuments()
                    review != null -> closePortraitReview()
                    viewer != null -> if((viewer as? GalleryView)?.back()!=true) closeViewer()
                    dialValue != null -> cancelZoomGesture()
                    burst != null -> burstHold.cancel()
                    opened -> showControls(false)
                    pano != null -> cancelPanorama()
                    currentMode == Mode.PRO -> switchTo(Mode.PHOTO)
                    recording != null -> stopRecording()
                    ticks > 0 -> { ticks=0; refresh() }
                    else -> { isEnabled=false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
        if(allowed(Manifest.permission.CAMERA)) setupCamera() else capturePerm.launch(Manifest.permission.CAMERA)
        updateThumbnail()
        io.execute {
            val old=System.currentTimeMillis()-24*60*60*1000L
            cacheDir.listFiles()?.filter { (it.name.startsWith("scan_")||it.name.startsWith("portrait_review_")||it.name.startsWith("burst_capture_"))&&it.lastModified()<old }?.forEach { it.delete() }
        }
    }
    private fun shortcutMode(intent:Intent?) = when(intent?.action) {
        "app.icam.camera.OPEN_VIDEO" -> Mode.VIDEO
        "app.icam.camera.OPEN_PORTRAIT" -> Mode.PORTRAIT
        "app.icam.camera.OPEN_DOCUMENTS" -> Mode.DOCS
        else -> null
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        val mode=shortcutMode(intent) ?: return
        if(viewer!=null || review!=null || docReview!=null || taking || recording!=null || stopping || docPages.isNotEmpty() || pano!=null) {
            msg("Finish the current capture before switching modes."); return
        }
        setIntent(intent)
        if(mode in modes()) switchTo(mode) else msg("This mode is not available on this camera.")
    }
    override fun onSaveInstanceState(state:Bundle) {
        state.putString("mode",currentMode.name); state.putString("ratio",ratio.name)
        super.onSaveInstanceState(state)
    }
    private fun rememberCamera() {
        if(camPrefs().getBoolean("rememberCamera",false)) camPrefs().edit()
            .putString("lastMode",currentMode.name).putString("lastRatio",ratio.name).apply()
    }
    private fun readToggles() {
        zoomHaptics=camPrefs().getBoolean("zoomHaptics",true); levelEnabled=camPrefs().getBoolean("horizonLevel",false)
        gridOn=camPrefs().getBoolean("gridEnabled",false); framing.grid=gridOn
        rememberCamera(); refresh()
    }
    private fun hideBars() {
        WindowInsetsControllerCompat(window,window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) { super.onWindowFocusChanged(hasFocus); if(hasFocus) hideBars() }
    override fun onPause() {
        liveGlass?.stop()
        cancelZoomGesture(); burstHold.cancel(); releaseBurst()
        super.onPause()
    }
    override fun onStop() {
        super.onStop(); sensorsActive=false; orientationEvents.disable(); clearPreviewCover(); closeViewer(); cancelPanorama()
        unlockFocus(); if(recording!=null) stopRecording(); ticks=0; refresh()
    }
    override fun onDestroy() {
        cancelZoomGesture(); burstHold.cancel(); releaseBurst()
        ui.removeCallbacksAndMessages(null); clearPreviewCover()
        review?.let { session -> if(!session.saving) io.execute { session.source.delete() } }
        review=null
        docReview=null
        val leftovers=docPages.toList(); docPages.clear()
        val unexported=stagedPdf; stagedPdf=null
        io.execute { leftovers.forEach { it.delete() }; unexported?.delete() }
        camera?.cameraInfo?.zoomState?.removeObservers(this)
        unsupportedDialog?.dismiss(); peaking.close()
        io.execute { if(localRenderer.isInitialized()) portraitRenderer.close() }
        super.onDestroy()
    }
    private fun allowed(p:String) = ContextCompat.checkSelfPermission(this,p)==PackageManager.PERMISSION_GRANTED
    private fun setHint(text:String, actionable:Boolean = false) {
        hint.text=word(text); hint.visibility = if(text.isEmpty()) View.GONE else View.VISIBLE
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
        liveGlass?.start()
        sensorsActive=true; refresh()
        if(::orientationEvents.isInitialized && orientationEvents.canDetectOrientation()) orientationEvents.enable()
        if(::hint.isInitialized && allowed(Manifest.permission.CAMERA) && provider==null && !binding) setupCamera()
    }
    private fun msg(text:String) = Toast.makeText(this,word(text),Toast.LENGTH_SHORT).show()
    private fun createUi() {
        val palette=camTheme
        root=FrameLayout(this).apply {
            background=palette.backdrop()
            layoutDirection=if(camRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        setContentView(root)
        root.setOnApplyWindowInsetsListener { _,insets ->
            if(Build.VERSION.SDK_INT>=28) {
                cutoutTop=insets.displayCutout?.safeInsetTop ?: 0
                cutoutBottom=insets.displayCutout?.safeInsetBottom ?: 0
            }
            review?.view?.setSafePadding(cutoutTop,cutoutBottom)
            docReview?.view?.setSafePadding(cutoutTop,cutoutBottom)
            arrange(true)
            insets
        }
        mask=View(this)
        root.addView(mask,FrameLayout.LayoutParams(-1,-1))
        preview=PreviewView(this).apply { implementationMode=PreviewView.ImplementationMode.COMPATIBLE; scaleType=PreviewView.ScaleType.FILL_CENTER; setBackgroundColor(0xFF080808.toInt()) }
        root.addView(preview,FrameLayout.LayoutParams(1,1)); installGestures()
        transitionCover=ImageView(this).apply {
            scaleType=ImageView.ScaleType.CENTER_CROP; visibility=View.GONE
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(transitionCover,FrameLayout.LayoutParams(1,1))
        peaking=FocusPeaking(this,preview); root.addView(peaking,FrameLayout.LayoutParams(1,1))
        framing=FramingOverlay(this); root.addView(framing,FrameLayout.LayoutParams(1,1))
        horizon=HorizonView(this); root.addView(horizon,FrameLayout.LayoutParams(1,1))
        lowerScrim=View(this).apply {
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00000000,0x24000000,0x70000000))
        }
        root.addView(lowerScrim,FrameLayout.LayoutParams(1,1))
        focusLockLabel=label("AE/AF LOCK",12f,GOLD).apply {
            background=pill(0xEE27241A.toInt(),dp(14).toFloat()); visibility=View.GONE
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
            contentDescription=word("Exposure and focus locked. Tap to unlock")
            setOnClickListener { unlockFocus() }
        }
        root.addView(focusLockLabel)
        hint=label("",14f,WHITE).apply { maxLines=3; setPadding(dp(14),dp(6),dp(14),dp(6)); background=pill(0xCE252525.toInt(),dp(18).toFloat()) }
        root.addView(hint)
        info=label("",13f,WHITE).apply { letterSpacing=.06f; background=pill(GLASS,dp(15).toFloat(),0x22FFFFFF) }
        root.addView(info)
        burstCounter=label("",13f,GOLD).apply {
            letterSpacing=.04f; background=pill(GLASS,dp(16).toFloat(),0x38FFFFFF)
            visibility=View.GONE; importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        root.addView(burstCounter)
        videoSettings=label("",11f).apply {
            background=palette.surface(context,20)
            setOnClickListener { videoSettingsDialog() }
        }
        root.addView(videoSettings)
        panoGuide=label("",13f,WHITE).apply {
            setPadding(dp(10),dp(4),dp(10),dp(4)); maxLines=3
            background=pill(0xD5252525.toInt(),dp(14).toFloat())
        }
        root.addView(panoGuide)
        panoGuide.setOnClickListener {
            if(currentMode==Mode.PORTRAIT && !taking && !binding && panoAvailable && bokehSupported()) {
                pick("Portrait processing",arrayOf("Adjustable blur (people)","Phone effect (fixed strength)"),if(portraitUsingNative) 1 else 0) {
                    val native=it==1
                    if(native!=portraitUsingNative) {
                        preferOemPortrait=native; getPreferences(0).edit().putBoolean("oemPortrait",native).apply()
                        showPreviewCover(); bindCamera()
                    }
                }
            }
        }
        fun panoButton(title:String,action:()->Unit)=label(title,12f).apply {
            background=pill(GLASS,dp(16).toFloat(),0x50FFFFFF)
            setOnClickListener { action() }
            root.addView(this)
        }
        panoDone=panoButton("Finish") { if(currentMode==Mode.DOCS) exportDocuments() else finishPanorama() }
        panoCancel=panoButton("Cancel") { if(currentMode==Mode.DOCS) confirmDiscardDocuments() else cancelPanorama() }
        shutter=Glyph(this,"shutter","Take photo",false).apply {
            setOnClickListener { pressShutter() }
            setOnTouchListener { v, event -> currentMode==Mode.PHOTO && burstHold.onTouch(v,event) }
        }
        flip=Glyph(this,"flip","Switch camera").apply { setOnClickListener { flipCamera() } }
        controls=Glyph(this,"dots","Camera controls").apply { setOnClickListener { showControls(true) } }
        exposure=Glyph(this,"exposure","Exposure").apply { setOnClickListener { showControls(true); exposureDialog() } }
        quickFlash=Glyph(this,"flash","Flash",false).apply { setOnClickListener { toggleFlash() } }
        quickGrid=Glyph(this,"grid","Grid",false).apply { setOnClickListener { toggleGrid() }; setOnLongClickListener { toggleLevel(); true } }
        root.addView(shutter); root.addView(flip); root.addView(controls); root.addView(exposure); root.addView(quickFlash); root.addView(quickGrid)
        gallery=FrameLayout(this).apply {
            background=palette.surface(context,32); outlineProvider=ViewOutlineProvider.BACKGROUND; clipToOutline=true
            contentDescription=word("Recent captures"); setOnClickListener { openViewer() }
        }
        gallery.addView(Glyph(this,"photo","",false).apply { importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO },FrameLayout.LayoutParams(-1,-1))
        thumb=CircleThumbnail(this).apply { scaleType=ImageView.ScaleType.CENTER_CROP }
        gallery.addView(thumb,FrameLayout.LayoutParams(-1,-1)); root.addView(gallery)
        bar=ModeStrip(this) { label ->
            val mode=Mode.values().firstOrNull { it.label==label }
            if(mode!=null) switchTo(mode)
            mode!=null&&mode==currentMode
        }
        root.addView(bar)
        zoomDial=ZoomDial(this)
        root.addView(zoomDial)
        zoomRow=ZoomStrip(this,::canDial,::beginDial,::dragDial,::endDial).apply {
            orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER
            background=palette.surface(context,24)
        }
        root.addView(zoomRow)
        glass=View(this).apply { setBackgroundColor(0x14000000); setOnClickListener { showControls(false) }; visibility=View.GONE }
        root.addView(glass,FrameLayout.LayoutParams(-1,-1))
        sheet=FrostedControls(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.TOP; if(palette!=CamTheme.GLASS) background=palette.surface(context,35); setPadding(dp(14),0,dp(14),dp(12)); isClickable=true; visibility=View.GONE }
        root.addView(sheet)
        editShortcuts=label("Edit",12f).apply {
            background=pill(GLASS,dp(16).toFloat(),0x40FFFFFF); setOnClickListener { editShortcutsDialog() }; visibility=View.GONE
        }
        root.addView(editShortcuts)
        settingsButton=Glyph(this,"gear","Settings").apply {
            setOnClickListener { showCameraSettings(::readToggles,::recreate) }
        }
        root.addView(settingsButton)
        if(palette==CamTheme.GLASS) {
            liveGlass=LiveCameraGlass(preview) {
                !binding && !taking && dialValue==null && outgoing==null && !bar.isMoving &&
                    viewer==null && review==null && docReview==null
            }.also { frost ->
                zoomRow.background=frost.plate(zoomRow,dp(24).toFloat())
                bar.background=frost.plate(bar,dp(27).toFloat())
                gallery.background=frost.plate(gallery,dp(32).toFloat())
                for(button in listOf(exposure,controls,flip,settingsButton))
                    button.livePlate=frost.plate(button,dp(24).toFloat())
            }
        }
        root.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> arrange(false) }
        setHint("Starting camera…")
        refresh()
    }
    private fun arrange(force:Boolean) {
        val w=root.width; val h=root.height
        if(w==0||h==0 || (!force && w==lastLayoutW && h==lastLayoutH)) return
        lastLayoutW=w; lastLayoutH=h
        val center=w/2
        fun directional(x:Int)=if(camRtl) w-x else x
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
        val zoomY=shutterY-u(77)
        val shutterTop=shutterY-u(79)/2
        val dockFourThree=dockFourThreeZoom
        val photoZoom=currentMode==Mode.PHOTO
        val dockReadout=photoZoom || dockFourThree
        val dialBottom=if(dockReadout) shutterTop-u(16) else shutterY-u(47)
        val large=currentMode!=Mode.DOCS && currentMode!=Mode.PANO
        val frameTop=if(large) max(cutoutTop+u(62),(h*.101).roundToInt()) else max(cutoutTop+u(68),(h*.115).roundToInt())
        val frameBottom=(if(dockFourThree) dialBottom else if(large) baseline-u(20) else zoomY-u(28)).coerceAtLeast(frameTop+1)
        val box=CameraFrame.fit(if(large) w else w-2*u(8),frameTop,frameBottom,framingAspect.toFloat())
        // Dock the whole 4:3 image boundary to the strip, not across the white shutter.
        // Keep the original aspect and use full width if it fits above the capture row.
        val realTop=if(dockFourThree) frameBottom-box.height else box.top
        val realWidth=box.width
        val realHeight=box.height
        place(preview,(w-realWidth)/2,realTop,realWidth,realHeight)
        place(transitionCover,(w-realWidth)/2,realTop,realWidth,realHeight)
        place(peaking,(w-realWidth)/2,realTop,realWidth,realHeight)
        place(framing,(w-realWidth)/2,realTop,realWidth,realHeight)
        place(horizon,(w-realWidth)/2,realTop,realWidth,realHeight)
        val scrimStart=max(realTop,zoomY-u(55))
        val scrimHeight=realTop+realHeight-scrimStart
        lowerScrim.visibility=if(large && scrimHeight>0) View.VISIBLE else View.GONE
        if(scrimHeight>0) place(lowerScrim,(w-realWidth)/2,scrimStart,realWidth,scrimHeight)
        centered(focusLockLabel,realTop+u(if(currentMode==Mode.PORTRAIT) 101 else 21),u(132),u(32))
        centered(hint,realTop+realHeight/2,min(w-u(30),u(350)),u(78))
        centered(info,cutoutTop+u(35),u(84),u(31))
        // The Photo counter is inside the preview, below the optional AE/AF lock badge.
        // Camera buttons keep independent touch bounds as the preview expands.
        centered(burstCounter,realTop+u(61),u(90),u(28))
        centerAt(videoSettings,directional(u(61)),cutoutTop+u(34),u(106),u(38))
        centerAt(settingsButton,directional(w-u(32)),cutoutTop+u(34),u(46))
        centered(panoGuide,realTop+u(47),min(w-u(24),u(316)),u(68))
        centerAt(quickFlash,center-u(21),cutoutTop+u(35),u(38))
        centerAt(quickGrid,center+u(21),cutoutTop+u(35),u(38))
        val editWidth=if(currentMode==Mode.VIDEO) max(u(50),kotlin.math.ceil(editShortcuts.paint.measureText(editShortcuts.text.toString())).toInt()+u(10)) else u(50)
        centerAt(editShortcuts,u(60),max(cutoutTop+u(23),u(27)),editWidth,u(29))
        centered(shutter,shutterY,u(79))
        val edge=(w*.143).roundToInt()
        centerAt(exposure,directional(edge),shutterY,u(50)); centerAt(controls,directional(w-edge),shutterY,u(50))
        centerAt(panoCancel,edge,shutterY,u(68),u(44)); centerAt(panoDone,w-edge,shutterY,u(68),u(44))
        centerAt(gallery,directional(edge),baseline,u(48)); centerAt(flip,directional(w-edge),baseline,u(50))
        centered(bar,baseline,min(u(225),w-2*edge-u(54)),u(47))
        val zoomHeight=u(42)
        val zoomTop=when {
            dockFourThree -> shutterTop-u(24)-zoomHeight
            photoZoom && effectiveRatio!=Ratio.WIDE -> shutterTop-u(4)-zoomHeight
            else -> zoomY-u(21)
        }
        zoomRow.layoutParams=FrameLayout.LayoutParams(-2,zoomHeight,Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin=zoomTop }
        val dialWidth=if(dockFourThree) realWidth else w
        zoomDial.dockValueToStrip=dockReadout
        val dialHeight=u(124)+if(dockReadout) dp(ZoomDial.STRIP_HEIGHT_DP) else 0
        place(zoomDial,(w-dialWidth)/2,dialBottom-dialHeight,dialWidth,dialHeight)
        val sh = when {
            currentMode==Mode.VIDEO -> min(u(323),(h*.57f).roundToInt())
            camTheme==CamTheme.GLASS -> min(u(374),(h*.57f).roundToInt())
            else -> min(u(456),(h*.62f).roundToInt())
        }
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
    private fun extensionSupported(mode:Int)= (lens to mode) !in disabledExtensions &&
        runCatching { extensions?.isExtensionAvailable(baseSelector(),mode)==true }.getOrDefault(false)
    private fun bokehSupported()=extensionSupported(ExtensionMode.BOKEH)
    private fun portraitAvailable()=bokehSupported() || panoAvailable
    private fun softwarePortrait()=currentMode==Mode.PORTRAIT&&!portraitUsingNative
    private fun useOemPortrait()=bokehSupported()&&(preferOemPortrait||!panoAvailable)
    private fun extensionMode()=when(currentMode){ Mode.PORTRAIT->ExtensionMode.BOKEH.takeIf { useOemPortrait() }; Mode.NIGHT->ExtensionMode.NIGHT; else->null }
    private fun availableVideo()=cameraId?.let { id -> videoCache[id].orEmpty().filter { id to it !in disabledVideo } }.orEmpty()
    private fun targetQuality() = videoQuality?.takeIf { it in videoQualities } ?: negotiatedQuality?.takeIf { it in videoQualities } ?: videoQualities.keys.firstOrNull()
    private fun rawSupported()=proCaps.raw && cameraId !in rawUnavailable
    private fun flashAvailable()=camera?.cameraInfo?.hasFlashUnit()==true && currentMode in listOf(Mode.PHOTO,Mode.VIDEO)
    private fun alternateAvailable()=runCatching{ provider?.hasCamera(if(lens==CameraSelector.LENS_FACING_BACK) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA)==true }.getOrDefault(false)
    private fun bindCamera() {
        cancelZoomGesture(); burstHold.cancel(); releaseBurst()
        val p=provider ?: return
        if(binding || isDestroyed) return
        binding=true
        val generation=++bindingGeneration
        unlockFocus()
        automaticExposure=null; applyingPro=false; proNeedsConfirmation=false
        val requested=currentMode
        val hadRaw=rawPair
        if (currentMode!=Mode.PRO) rawPair=false
        camera?.cameraInfo?.zoomState?.removeObservers(this)
        camera?.cameraInfo?.cameraState?.removeObservers(this)
        camera?.cameraControl?.enableTorch(false)
        camera=null; photo=null; video=null; portraitUsingNative=false
        p.unbindAll()
        activeVideo=null
        negotiatedQuality=null
        framing.clear()
        preview.setRenderEffectCompat(if(currentMode in listOf(Mode.VIDEO,Mode.PANO,Mode.PRO,Mode.DOCS)) PhotoStyle.ORIGINAL else captureStore.style)
        setHint(if(outgoing==null) "Starting camera…" else ""); refresh()
        try {
            if(!p.hasCamera(baseSelector())) {
                lens=if(lens==CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                check(p.hasCamera(baseSelector()))
            }
            val base=baseSelector()
            val baseInfo=p.getCameraInfo(base)
            cameraId=CaptureCapabilities.id(baseInfo)
            panoAvailable=CaptureCapabilities.panorama(baseInfo)
            panoFov=CaptureCapabilities.panoramaFov(baseInfo)
            proCaps=CaptureCapabilities.pro(baseInfo)
            if(rawPair&&!rawSupported()) rawPair=false
            if(currentMode==Mode.PRO&&!proCaps.available || currentMode in listOf(Mode.PANO,Mode.DOCS)&&!panoAvailable ||
                currentMode==Mode.PORTRAIT&&!portraitAvailable() || extensionMode()?.let { !extensionSupported(it) }==true) currentMode=Mode.PHOTO
            if(requested!=currentMode) preview.setRenderEffectCompat(captureStore.style)
            val selector=extensionMode()?.let { extensions!!.getExtensionEnabledCameraSelector(base,it) } ?: base
            val rotation=preview.display?.rotation ?: Surface.ROTATION_0
            val aspect=if(currentMode==Mode.VIDEO || effectiveRatio==Ratio.WIDE) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
            val preferred=AspectRatioStrategy(aspect,AspectRatioStrategy.FALLBACK_RULE_AUTO)
            fun buildPreview(): Preview {
                val builder=Preview.Builder().setTargetRotation(rotation).setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(preferred).build())
                if(currentMode==Mode.PRO) Camera2Interop.Extender(builder).setSessionCaptureCallback(object:CameraCaptureSession.CaptureCallback(){
                    override fun onCaptureCompleted(session:CameraCaptureSession,request:CaptureRequest,result:TotalCaptureResult){
                        if (generation!=bindingGeneration || result.get(CaptureResult.CONTROL_AE_MODE)==CaptureRequest.CONTROL_AE_MODE_OFF) return
                        val iso=result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
                        val time=result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
                        automaticExposure=iso to time
                    }
                })
                return builder.build()
            }
            fun previewWithSurface()=buildPreview().apply { setSurfaceProvider(preview.surfaceProvider) }
            fun bind(pre:Preview, capture:UseCase, viewport:Rational?):Camera {
                if(viewport==null) return p.bindToLifecycle(this,selector,pre,capture)
                val view=ViewPort.Builder(viewport,rotation).setScaleType(ViewPort.FILL_CENTER).build()
                val group=UseCaseGroup.Builder().setViewPort(view).addUseCase(pre).addUseCase(capture).build()
                return p.bindToLifecycle(this,selector,group)
            }
            val crop=effectiveRatio.value
            fun bindVideo(input:VideoCapture<Recorder>, source:android.util.Size?):Camera {
                input.targetRotation=if(uprightWide) rotation else physicalRotation
                val frame=crop ?: source?.let { Rational(min(it.width,it.height),max(it.width,it.height)) }
                return bind(previewWithSurface(),input,frame)
            }
            if(currentMode==Mode.VIDEO){
                val id=cameraId
                videoQualities=CaptureCapabilities.videoQualities(baseInfo)
                if(id!=null && id !in videoCache) videoCache[id]=CaptureCapabilities.video(baseInfo,::buildPreview)
                val available=availableVideo()
                val q=targetQuality()
                val native=VideoRatePolicy.native60(available,q)
                if(recheck60) videoRate=if(native!=null) VideoRate.NATIVE_60 else VideoRate.AVAILABLE
                if(videoRate==VideoRate.NATIVE_60 && native==null) { recheck60=true; videoRate=VideoRate.AVAILABLE }
                val requested=if(videoRate==VideoRate.NATIVE_60) native else
                    available.filter { it.fps<60 }.let { VideoRatePolicy.fastest(it,q) }
                if(requested!=null) {
                    try {
                        val input=requested.video()
                        val bound=bindVideo(input,requested.size)
                        check(input.resolutionInfo?.resolution==requested.size) { "Requested video size was not negotiated" }
                        camera=bound; video=input; activeVideo=requested; negotiatedQuality=requested.quality
                    } catch(e:Exception) {
                        Log.w("icam","Video preset unavailable",e)
                        if(id!=null) disabledVideo.add(id to requested)
                        p.unbindAll()
                        if(requested.fps==60) { videoRate=VideoRate.AVAILABLE; recheck60=true }
                    }
                }
                if(camera==null){
                    val requestedQuality=q?.let { listOf(it) } ?: qualityNames.keys.toList()
                    val choices=QualitySelector.fromOrderedList(requestedQuality,FallbackStrategy.lowerQualityThan(requestedQuality.last()))
                    try {
                        video=VideoCapture.Builder(Recorder.Builder().setQualitySelector(choices).build()).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
                        camera=bindVideo(checkNotNull(video),q?.let { videoQualities[it] })
                    } catch(e:Exception) {
                        p.unbindAll(); video=VideoCapture.Builder(Recorder.Builder().build()).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
                        camera=bindVideo(checkNotNull(video),null)
                    }
                    negotiatedQuality=VideoRatePolicy.qualityFor(videoQualities,video?.resolutionInfo?.resolution)
                }
                if(videoQuality!=null && negotiatedQuality!=null && videoQuality!=negotiatedQuality) {
                    videoQuality=negotiatedQuality; msg("That resolution is unavailable on this camera.")
                }
                if(recheck60 && camera!=null) {
                    recheck60=false
                    if(activeVideo?.fps!=60) ui.post {
                        if(generation==bindingGeneration && !isDestroyed && recording==null) show60Fallback()
                    }
                }
            } else {
                fun chooseResolution(forceHigh:Boolean): ResolutionSelector {
                    val choice=ResolutionSelector.Builder().setAspectRatioStrategy(preferred).setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    if(forceHigh) choice.setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                    if(ratio==Ratio.NATIVE || currentMode in listOf(Mode.PRO,Mode.PANO,Mode.DOCS)) choice.setResolutionFilter { sizes, _ -> sizes.sortedByDescending { it.width.toLong()*it.height } }
                    return choice.build()
                }
                fun buildPhoto(forceHigh:Boolean) = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(100).setTargetRotation(rotation)
                    .setResolutionSelector(chooseResolution(forceHigh))
                    .setOutputFormat(if(rawPair) ImageCapture.OUTPUT_FORMAT_RAW_JPEG else ImageCapture.OUTPUT_FORMAT_JPEG).build()
                photo=buildPhoto(true)
                try { camera=bind(previewWithSurface(),checkNotNull(photo),crop) }
                catch(e:IllegalArgumentException) { p.unbindAll(); photo=buildPhoto(false); camera=bind(previewWithSurface(),checkNotNull(photo),crop) }
                portraitUsingNative=currentMode==Mode.PORTRAIT&&selector!==base
                photo?.flashMode=if(flashAvailable()) flash else ImageCapture.FLASH_MODE_OFF
                updateCaptureOrientation()
                photo?.resolutionInfo?.resolution?.let { sz -> nativeFrame=max(sz.width,sz.height).toFloat()/min(sz.width,sz.height) }
            }
            currentZoom=camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
            camera?.cameraInfo?.zoomState?.observe(this) { currentZoom=it.zoomRatio; if(dialValue==null) updateZoom() }
            camera?.cameraInfo?.cameraState?.observe(this) { state ->
                if(generation==bindingGeneration && state.error?.code==CameraState.ERROR_STREAM_CONFIG) {
                    val selected=activeVideo
                    val id=cameraId
                    when {
                        currentMode==Mode.VIDEO && selected!=null && id!=null -> {
                            disabledVideo.add(id to selected)
                            if(selected.fps==60) { videoRate=VideoRate.AVAILABLE; recheck60=true }
                            ui.post { if(generation==bindingGeneration) { if(selected.fps!=60) msg("Video preset unavailable. Using another supported setting."); bindCamera() } }
                        }
                        currentMode==Mode.PRO && rawPair -> ui.post { if(generation==bindingGeneration) { revokeRaw(); bindCamera() } }
                        extensionMode()!=null -> ui.post { if(generation==bindingGeneration) { revokeExtension(); bindCamera() } }
                        else -> { clearPreviewCover(); setHint("Camera stream unavailable. Tap to retry.",true) }
                    }
                }
            }
            if(currentMode==Mode.PRO) applyPro(pro)
            setHint("")
        } catch (e:Exception){
            val fallback=when {
                currentMode==Mode.PRO && hadRaw -> { revokeRaw(); true }
                extensionMode()!=null -> { revokeExtension(); true }
                requested==Mode.PANO -> { panoAvailable=false; currentMode=Mode.PHOTO; msg("Panorama isn't available on this camera"); true }
                else -> false
            }
            if(fallback) ui.post { if(!isDestroyed && generation==bindingGeneration) bindCamera() } else failedCamera(e)
        } finally { binding=false; arrange(true); refresh(); if(opened) fillSheet() }
    }
    private fun revokeRaw() {
        rawPair=false; cameraId?.let { rawUnavailable.add(it) }; msg("RAW + JPEG isn't available on this camera")
    }
    private fun revokeExtension() {
        val extension=extensionMode()
        extension?.let { disabledExtensions.add(lens to it) }
        if(extension==ExtensionMode.BOKEH && portraitAvailable()) {
            msg("Using on-device Portrait for people on this camera")
            return
        }
        msg("${currentMode.label.lowercase().replaceFirstChar { it.uppercase() }} isn't available on this camera")
        currentMode=Mode.PHOTO
    }
    private fun updateCaptureOrientation() {
        photo?.targetRotation=if(currentMode==Mode.PANO || uprightWide) Surface.ROTATION_0 else physicalRotation
        if(recording==null && !uprightWide) video?.targetRotation=physicalRotation
    }
    private fun failedCamera(e:Exception) {
        Log.e("icam","Unable to start camera",e)
        binding=false; clearPreviewCover()
        setHint("Camera unavailable. Tap to retry.",true)
        refresh()
    }
    private fun flipCamera() {
        if(taking||ticks>0||recording!=null||stopping||binding||pano!=null||docPages.isNotEmpty()||!alternateAvailable()) return
        pro=ProSettings(); manualReference=null; rawPair=false
        lens=if(lens==CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        if(currentMode==Mode.VIDEO) recheck60=videoRate!=VideoRate.AVAILABLE
        bindCamera()
    }
    private fun modes(): List<Mode> = buildList {
        add(Mode.VIDEO); add(Mode.PHOTO)
        if (portraitAvailable()) add(Mode.PORTRAIT)
        if (extensionSupported(ExtensionMode.NIGHT)) add(Mode.NIGHT)
        if (panoAvailable) { add(Mode.PANO); add(Mode.DOCS) }
        if (currentMode==Mode.PRO) add(Mode.PRO)
    }
    private fun switchTo(m:Mode) {
        if(taking||burst!=null||ticks>0||recording!=null||stopping||binding||pano!=null||docPages.isNotEmpty()||m==currentMode) return
        cancelZoomGesture(); burstHold.cancel()
        if(m==Mode.PRO && !proCaps.available) return
        if(m!=Mode.PRO && m !in modes()) return
        // Photo and the software portrait use the very same preview and full-resolution capture.
        val sameCamera=camera!=null && photo!=null && !useOemPortrait() && !portraitUsingNative &&
            setOf(m,currentMode)==setOf(Mode.PHOTO,Mode.PORTRAIT) && !uprightWide && ratio!=Ratio.UPRIGHT_WIDE
        if(!sameCamera || liveGlass!=null) showPreviewCover(modeChange=true, sameCamera=sameCamera)
        if(currentMode==Mode.PRO){ pro=ProSettings(); manualReference=null; rawPair=false }
        unlockFocus(); currentMode=m; rememberCamera(); showControls(false)
        if(!sameCamera) bindCamera()
        arrange(true); refresh()
    }
    private fun showPreviewCover(modeChange:Boolean=false,sameCamera:Boolean=false) {
        clearPreviewCover()
        if(preview.previewStreamState.value!=PreviewView.StreamState.STREAMING) return
        val softened=modeChange && liveGlass!=null && glassMotionEnabled()
        if(sameCamera && !softened) return
        // Reuse an already blurred, tiny preview frame; avoid a full-size capture on a mode tap.
        val frame=if(softened) liveGlass?.frame?.copy(Bitmap.Config.ARGB_8888,false)
            else runCatching { preview.bitmap }.getOrNull()
        if(frame==null) return
        if(frame.width<2||frame.height<2) { frame.recycle(); return }
        outgoing=frame
        transitionCover.setImageBitmap(frame); transitionCover.alpha=if(sameCamera) .72f else 1f; transitionCover.visibility=View.VISIBLE
        val token=transitionToken
        ui.postDelayed({ if(token==transitionToken) fadePreviewCover() },if(sameCamera) 24L else 670L)
    }
    private fun fadePreviewCover() {
        if(outgoing==null||coverFading) return
        coverFading=true
        val token=transitionToken
        transitionCover.animate().alpha(0f).setDuration(145).withEndAction { if(token==transitionToken) clearPreviewCover() }.start()
    }
    private fun clearPreviewCover() {
        transitionToken++; coverFading=false
        if(!::transitionCover.isInitialized) return
        transitionCover.animate().cancel(); transitionCover.setImageDrawable(null); transitionCover.visibility=View.GONE
        outgoing=null
    }
    private fun swipeMode(dx:Float) { bar.stepBy(if((dx<0)!=camRtl) 1 else -1) }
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
        if(currentMode==Mode.PANO||currentMode==Mode.PRO) return
        val point=preview.meteringPointFactory.createPoint(x,y)
        unlockFocus(cancelMetering=false)
        val wantsLock=hold && currentMode in listOf(Mode.PHOTO,Mode.PORTRAIT) && supportsExposureLock(cam)
        val action=FocusMeteringAction.Builder(point,FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).apply {
            if(wantsLock) disableAutoCancel() else setAutoCancelDuration(4,TimeUnit.SECONDS)
        }.build()
        if(!cam.cameraInfo.isFocusMeteringSupported(action)) {
            if(hold) msg("Focus and exposure lock aren't available on this camera")
            return
        }
        framing.focus(x,y,false,cam.cameraInfo.exposureState.isExposureCompensationSupported)
        val metering=cam.cameraControl.startFocusAndMetering(action)
        if(!hold) return
        if(!wantsLock) { msg("Focus and exposure lock aren't available in this mode or on this camera"); return }
        val token=holdGeneration
        metering.addListener({
            if(token!=holdGeneration||cam!==camera||isDestroyed) return@addListener
            val lockedFocus=runCatching { metering.get().isFocusSuccessful }.getOrDefault(false)
            if(!lockedFocus) {
                cam.cameraControl.cancelFocusAndMetering()
                msg("Couldn't lock focus. Try a well-lit subject with detail.")
            } else {
                val setting=Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(
                    CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK,true).build())
                exposureLocked=true // A tap must queue the unlock even if the camera hasn't acknowledged the lock yet.
                setting.addListener({
                    if(token==holdGeneration&&cam===camera&&!isDestroyed) {
                        if(runCatching { setting.get(); true }.getOrDefault(false)) {
                            confirmedLock=true
                            framing.focus(x,y,true,cam.cameraInfo.exposureState.isExposureCompensationSupported)
                            focusLockLabel.visibility=if(!opened&&review==null) View.VISIBLE else View.GONE
                        } else { unlockFocus(); msg("This camera couldn't lock exposure") }
                    }
                },main)
            }
        },main)
    }
    private fun supportsExposureLock(cam:Camera)=runCatching {
        val info=Camera2CameraInfo.from(cam.cameraInfo)
        info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE)==true &&
            Camera2CameraInfo.extractCameraCharacteristics(cam.cameraInfo).availableCaptureRequestKeys.contains(CaptureRequest.CONTROL_AE_LOCK)
    }.getOrDefault(false)
    private fun unlockFocus(cancelMetering:Boolean=true) {
        holdGeneration++
        val wasLocked=exposureLocked
        exposureLocked=false; confirmedLock=false
        if(::focusLockLabel.isInitialized) focusLockLabel.visibility=View.GONE
        if(wasLocked) {
            camera?.let { cam ->
                runCatching { Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(
                    CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK,false).build()) }
                if(cancelMetering) cam.cameraControl.cancelFocusAndMetering()
            }
            if(::framing.isInitialized) framing.clear()
        }
    }
    private fun updateHorizon() {
        if(::horizon.isInitialized) horizon.watch(sensorsActive&&levelEnabled&&!opened&&review==null&&docReview==null&&currentMode !in listOf(Mode.PANO,Mode.DOCS))
    }
    private fun toggleLevel() {
        if(!horizon.supported) { msg("No motion sensor available for the level"); return }
        levelEnabled=!levelEnabled
        getPreferences(0).edit().putBoolean("horizonLevel",levelEnabled).apply()
        updateHorizon(); if(opened) fillSheet()
        msg(if(levelEnabled) "Horizon level on" else "Horizon level off")
    }
    private fun zoom(value:Float) {
        if(currentMode==Mode.PANO) return
        val c=camera?:return; val zs=c.cameraInfo.zoomState.value?:return
        c.cameraControl.setZoomRatio(value.coerceIn(zs.minZoomRatio,zs.maxZoomRatio))
    }
    private fun zoomText(value:Float) = ratioLabel(value)
    private fun cancelZoomGesture() { if(::zoomRow.isInitialized) zoomRow.cancelGesture() }
    private fun canDial() = !opened && burst==null && !binding && currentMode !in listOf(Mode.PANO,Mode.DOCS) &&
        camera?.cameraInfo?.zoomState?.value?.let { it.maxZoomRatio-it.minZoomRatio >= .05f } == true
    private fun zoomMarks(low:Float, high:Float) =
        (listOf(low,1f,2f,5f,10f,20f,50f,high).filter { it in low..high }.distinct().sorted())
            .fold(mutableListOf<Float>()) { marks, n -> marks.apply { if(lastOrNull()?.let { n-it>=.075f } != false) add(n) } }

    private fun dialTravel()=if(zoomDial.dockValueToStrip) 0f else dp(8).toFloat()
    private fun beginDial():Boolean {
        val z=camera?.cameraInfo?.zoomState?.value ?: return false
        if(!canDial()) return false
        dialStart=currentZoom.coerceIn(z.minZoomRatio,z.maxZoomRatio)
        dialValue=dialStart
        dialHaptics=zoomMarks(z.minZoomRatio,z.maxZoomRatio)
        dialLabels=wholeZoomMarks(z.minZoomRatio,z.maxZoomRatio,dialHaptics)
        zoomDial.drawZoom(dialStart,z.minZoomRatio,z.maxZoomRatio,dialLabels,zoomText(dialStart))
        zoomDial.animate().cancel(); zoomRow.animate().cancel()
        if(zoomDial.dockValueToStrip) lowerScrim.alpha=0f
        zoomDial.alpha=0f; zoomDial.translationY=dialTravel(); zoomDial.visibility=View.VISIBLE
        val spring=liveGlass!=null && glassMotionEnabled()
        zoomDial.pivotY=zoomDial.height.toFloat()
        zoomDial.scaleX=1f; zoomDial.scaleY=if(spring) .975f else 1f
        zoomDial.animate().alpha(1f).translationY(0f).scaleY(1f).setDuration(if(spring) 208L else 155L)
            .setInterpolator(if(spring) glassSpring else null).start()
        // The pill keeps the original touch even while the dial crossfades into view.
        zoomRow.animate().alpha(0f).setDuration(110).start()
        return true
    }
    private fun dragDial(dx:Float) {
        val old=dialValue ?: return
        val z=camera?.cameraInfo?.zoomState?.value ?: return
        val low=z.minZoomRatio; val high=z.maxZoomRatio
        val travel=(zoomDial.width*.35f).coerceIn(dp(96).toFloat(),dp(158).toFloat())
        val value=dialRatio(dialStart,dx,low,high,travel)
        if(abs(value-old)<.0005f) return
        if(zoomHaptics && dialHaptics.any { mark -> (old<mark&&value>=mark)||(old>mark&&value<=mark) })
            zoomDial.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        dialValue=value
        zoomDial.drawZoom(value,low,high,dialLabels,zoomText(value))
        if(!dialFramePending) { dialFramePending=true; zoomDial.postOnAnimation(dialFrame) }
    }
    private fun endDial() {
        val value=dialValue ?: return
        zoomDial.removeCallbacks(dialFrame); dialFramePending=false
        dialValue=null; currentZoom=value; zoom(value)
        lowerScrim.alpha=1f
        zoomDial.animate().cancel(); zoomDial.animate().alpha(0f).translationY(dialTravel()).setDuration(150).setInterpolator(null)
            .withEndAction { if(dialValue==null) zoomDial.visibility=View.INVISIBLE }.start()
        zoomRow.animate().cancel()
        if(zoomVisible) zoomRow.animate().alpha(1f).setDuration(135).start()
        updateZoom()
    }
    private fun setZoomVisibility(visible:Boolean) {
        if(zoomVisible==visible && (visible || zoomRow.visibility==View.INVISIBLE)) return
        // Mark the state before canceling the gesture, which may call endDial/updateZoom.
        val changed=zoomVisible!=visible
        zoomVisible=visible
        if(!changed && !visible && !zoomRow.isEnabled) return
        zoomRow.isEnabled=visible
        if(!visible) cancelZoomGesture()
        zoomRow.animate().cancel()
        if(liveGlass==null || !glassMotionEnabled() || !zoomRow.isLaidOut) {
            zoomRow.alpha=if(visible) 1f else 0f
            zoomRow.visibility=if(visible) View.VISIBLE else View.INVISIBLE
        } else if(visible) {
            zoomRow.visibility=View.VISIBLE
            zoomRow.animate().alpha(1f).setDuration(140).start()
        } else {
            zoomRow.animate().alpha(0f).setDuration(115).withEndAction {
                if(!zoomVisible) zoomRow.visibility=View.INVISIBLE
            }.start()
        }
    }
    private fun updateZoom() {
        val state=camera?.cameraInfo?.zoomState?.value
        if(state==null||currentMode in listOf(Mode.PANO,Mode.DOCS)||opened){
            setZoomVisibility(false); return
        }
        setZoomVisibility(true)
        val low=state.minZoomRatio; val high=state.maxZoomRatio
        val presets=listOfNotNull(low.takeIf { it<.94f },1f.coerceIn(low,high),2f.takeIf { it in low..high },5f.takeIf { it in low..high }).distinct()
        if(presets!=zoomPresets) {
            cancelZoomGesture(); zoomPresets=presets; zoomRow.removeAllViews(); zoomSelected=null
            presets.forEachIndexed { index,n ->
                val t=label("",12f).apply {
                    if(camTheme==CamTheme.GLASS) setShadowLayer(dp(2).toFloat(),0f,dp(1).toFloat(),0xDD16161A.toInt())
                    setOnClickListener { zoom(n) }
                    setOnLongClickListener { zoomDialog(); true }
                }
                zoomRow.addView(t,LinearLayout.LayoutParams(dp(42),-1).apply { if(index<presets.lastIndex) marginEnd=dp(1) })
            }
        }
        val selected=presets.minByOrNull { abs(it-currentZoom) }
        presets.forEachIndexed { index,n ->
            val t=zoomRow.getChildAt(index) as TextView
            val chosen=n==selected
            val text=if(chosen) zoomText(currentZoom) else zoomText(n).removeSuffix("×").removePrefix("0")
            if(t.text!=text) t.text=text
            if(zoomSelected!=selected) {
                t.isSelected=chosen
                t.styleZoomPreset(chosen)
            }
            val description=if(chosen) word("Zoom %1\$s, current %2\$s",zoomText(n),zoomText(currentZoom)) else word("Zoom %s",zoomText(n))
            if(t.contentDescription!=description) t.contentDescription=description
            t.isEnabled=burst==null&&!binding
        }
        zoomSelected=selected
    }
    private fun refresh() {
        if(!::shutter.isInitialized) return
        peaking.watch(sensorsActive && currentMode==Mode.PRO && peakingEnabled && pro.focus!=null && !taking && !binding && !opened && viewer==null)
        val active=recording!=null
        val busy=taking||burst!=null||stopping||ticks>0||binding||applyingPro
        val canCapture=if(currentMode==Mode.VIDEO) video!=null else photo!=null
        val docs=currentMode==Mode.DOCS
        val docStack=docs&&docPages.isNotEmpty()
        shutter.isEnabled=(canCapture&&!busy&&(!docs||docPages.size<DocumentScan.PAGE_LIMIT))||active||ticks>0||burst!=null
        shutter.video=currentMode==Mode.VIDEO; shutter.recording=active
        shutter.contentDescription=word(when {
            burst!=null -> "Burst capture"; active -> "Stop recording"; ticks>0 -> "Cancel timer"; currentMode==Mode.VIDEO -> "Record video"
            currentMode==Mode.PANO && pano==null -> "Start panorama"
            currentMode==Mode.PANO -> "Add panorama frame"
            docs -> "Capture document page"
            else -> "Take photo"
        })
        settingsButton.visibility=if(opened||active||pano!=null||docStack) View.GONE else View.VISIBLE
        settingsButton.isEnabled=!busy
        flip.isEnabled=!busy&&!active&&!docStack&&pano==null&&alternateAvailable()
        gallery.isEnabled=!busy&&!active&&pano==null&&!docs; gallery.alpha=if(active||pano!=null) .45f else 1f
        controls.isEnabled=!busy&&!active&&pano==null&&!docStack
        exposure.isEnabled=camera?.cameraInfo?.exposureState?.isExposureCompensationSupported==true&&!active&&!busy && currentMode !in listOf(Mode.PANO,Mode.PRO,Mode.DOCS)
        quickFlash.isEnabled=flashAvailable()&&!active&&!busy
        val torch=camera?.cameraInfo?.torchState?.value==TorchState.ON
        quickFlash.crossed=if(currentMode==Mode.VIDEO) !torch else flash==ImageCapture.FLASH_MODE_OFF
        quickFlash.tint=if((currentMode==Mode.VIDEO&&torch)||(currentMode!=Mode.VIDEO&&flash==ImageCapture.FLASH_MODE_ON)) camTheme.accent else camTheme.text
        quickFlash.contentDescription=if(currentMode==Mode.VIDEO) word("Torch %s",word(if(torch) "On" else "Off")) else word("Flash %s",word(flashLabel()))
        val settings=getPreferences(0)
        quickFlash.visibility=if(active||currentMode !in listOf(Mode.PHOTO,Mode.VIDEO)||!settings.getBoolean("quickFlash",true)) View.INVISIBLE else View.VISIBLE
        quickGrid.visibility=if(active||currentMode in listOf(Mode.PANO,Mode.DOCS)||!settings.getBoolean("quickGrid",true)) View.INVISIBLE else View.VISIBLE
        val modeVisibility=if(opened) View.INVISIBLE else View.VISIBLE
        for(item in listOf(shutter,flip,controls,exposure,gallery,bar)) item.visibility=modeVisibility
        if(currentMode==Mode.PRO||currentMode==Mode.PANO) exposure.visibility=View.INVISIBLE
        if(pano!=null||docStack) controls.visibility=View.INVISIBLE
        if(docs) { gallery.visibility=View.INVISIBLE; exposure.visibility=View.INVISIBLE; if(docStack) flip.visibility=View.INVISIBLE }
        panoGuide.visibility=if((currentMode==Mode.PANO||currentMode==Mode.PORTRAIT||docs)&&!opened&&canCapture&&!binding) View.VISIBLE else View.GONE
        panoGuide.isClickable=currentMode==Mode.PORTRAIT&&panoAvailable&&bokehSupported()&&!busy
        panoGuide.isFocusable=panoGuide.isClickable
        panoGuide.text=word(when {
            docs && docWriting -> "Preparing your PDF…"
            docs && taking -> "Opening page…"
            docs && docPages.isEmpty() -> "Documents • Photograph the whole page"
            docs && docPages.size>=DocumentScan.PAGE_LIMIT -> word("%d pages • Export PDF to finish",docPages.size)
            docs -> word("%d pages • Add another or export PDF",docPages.size)
            softwarePortrait()&&taking -> "Preparing portrait…"
            softwarePortrait()&&panoGuide.isClickable -> "Adjustable blur for people • Tap for phone effect"
            softwarePortrait() -> "Adjustable blur for people • After capture"
            currentMode==Mode.PORTRAIT -> if(panoGuide.isClickable) "Phone effect (fixed) • Tap for adjustable blur" else "Phone effect • Fixed blur"
            taking && pano!=null -> "Aligning panorama…"
            panoCount==0 -> "Start panorama • Hold the phone upright"
            panoCount>=Panorama.LIMIT -> word("%d frames • Finish to save",panoCount)
            else -> word("%d frames • Turn slowly in one direction. Keep about half of the last view.",panoCount)
        })
        panoDone.visibility=if(pano!=null&&panoCount>=2||docStack) View.VISIBLE else View.GONE
        panoDone.text=word(if(docs) "Export PDF" else "Finish")
        panoDone.isEnabled=!taking; panoCancel.visibility=if(pano!=null||docStack) View.VISIBLE else View.GONE
        panoCancel.isEnabled=!docWriting
        focusLockLabel.visibility=if(confirmedLock&&!opened&&review==null&&docReview==null) View.VISIBLE else View.GONE
        videoSettings.visibility=if(currentMode==Mode.VIDEO&&!active&&!opened) View.VISIBLE else View.GONE
        videoSettings.isEnabled=!busy && video!=null
        val qualityName=negotiatedQuality?.let { qualityNames[it] } ?: word("Auto")
        val frameRate=if(videoRate==VideoRate.EXPORT_60) word("60 export") else activeVideo?.fps?.toString() ?: word("Auto")
        videoSettings.text="$qualityName · $frameRate"
        videoSettings.contentDescription=word("Video quality and frame rate, %s", videoSettings.text.toString())
        quickGrid.tint=if(gridOn) camTheme.accent else camTheme.text
        quickGrid.contentDescription=word("Grid %s",word(if(gridOn) "On" else "Off"))
        info.visibility=if(active||ticks>0) View.VISIBLE else View.INVISIBLE
        if(ticks>0) info.text=ticks.toString()
        val liveBurst=burst
        burstCounter.visibility=if(liveBurst!=null) View.VISIBLE else View.GONE
        if(liveBurst!=null) {
            burstCounter.text="${liveBurst.count} / ${BurstStore.LIMIT}"
            burstCounter.contentDescription=word("Burst: %1\$d of %2\$d photos saved",liveBurst.count,BurstStore.LIMIT)
        }
        val listed=if(currentMode==Mode.PRO) listOf(Mode.PHOTO,Mode.PRO) else modes()
        bar.sync(listed.map { it.label },currentMode.label,!active&&!busy&&pano==null&&!opened&&!docStack)
        bar.alpha=if(active) .54f else 1f
        updateZoom(); updateHorizon()
    }
    private fun flashLabel()=when (flash){ImageCapture.FLASH_MODE_ON->"On";ImageCapture.FLASH_MODE_OFF->"Off";else->"Auto"}
    private fun toggleFlash() {
        val c=camera ?: return
        if(!flashAvailable()){msg("No flash on this camera");return}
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
        if(open&&(ticks>0||taking||burst!=null||recording!=null||stopping||pano!=null||docPages.isNotEmpty()||binding)) return
        opened=open; glass.visibility=if(open) View.VISIBLE else View.GONE; sheet.visibility=glass.visibility; editShortcuts.visibility=glass.visibility
        if(open) { cancelZoomGesture(); sheet.freezeFrom(preview); fillSheet() } else sheet.clearFrost()
        refresh()
    }
    private data class Control(val label:String,val glyph:String,val value:String="",val click:()->Unit)
    private fun fillSheet() {
        sheet.removeAllViews()
        val handle=View(this).apply { background=pill(0xA0FFFFFF.toInt(),dp(3).toFloat()); contentDescription=word("Close controls"); setOnClickListener { showControls(false) } }
        sheet.addView(handle,LinearLayout.LayoutParams(dp(36),dp(4)).apply{gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(11);bottomMargin=dp(14)})
        val list=when(currentMode){
            Mode.VIDEO -> buildList {
                add(Control("TORCH","flash",if(camera?.cameraInfo?.torchState?.value==TorchState.ON) "On" else "Off",::toggleFlash))
                add(Control("EXPOSURE","exposure","",::exposureDialog))
                add(Control("GRID","grid",if(gridOn) "On" else "Off",::toggleGrid))
                add(Control("QUALITY","ratio",videoSettings.text.toString(),::videoSettingsDialog))
                add(Control("AUDIO","sound",if(allowed(Manifest.permission.RECORD_AUDIO)) "On" else "Optional") { msg("Microphone permission is offered when recording starts") })
                add(Control("ZOOM","ratio",zoomText(currentZoom),::zoomDialog))
                add(Control("ASPECT","ratio",effectiveRatio.label,::ratioDialog))
            }
            Mode.PRO -> buildList {
                if(proCaps.iso!=null) add(Control("ISO","exposure",pro.iso?.toString() ?: "Auto",::isoDialog))
                if(proCaps.time!=null) add(Control("SHUTTER","timer",pro.shutterNs?.let(::shutterLabel) ?: "Auto",::shutterDialog))
                if(proCaps.whiteBalance.isNotEmpty()) add(Control("WHITE BALANCE","styles",CaptureCapabilities.whiteBalances[pro.whiteBalance] ?: "Auto",::whiteBalanceDialog))
                if(proCaps.focusMax!=null) add(Control("FOCUS","focus",if(pro.focus==null) "Auto" else focusLabel(pro.focus!!),::manualFocusDialog))
                if(!rawPair) add(Control("ASPECT","ratio",effectiveRatio.label,::ratioDialog))
                if(proCaps.focusMax!=null) add(Control("PEAKING","focus",if(peakingEnabled) "On" else "Off") {
                    peakingEnabled=!peakingEnabled; camPrefs().edit().putBoolean("peaking",peakingEnabled).apply()
                    showControls(false); if(peakingEnabled && pro.focus==null) msg("Choose manual focus to see sharp edges.")
                })
                add(Control("PRESET","check",if(savedPro()!=null) "Saved" else "None",::proPresetDialog))
                if(rawSupported()) add(Control("FORMAT","photo",if(rawPair) "RAW + JPEG" else "JPEG",::proFormatDialog))
                add(Control("ZOOM","ratio",zoomText(currentZoom),::zoomDialog))
                add(Control("AUTO","flash","Reset") { applyPro(ProSettings()); fillSheet() })
                add(Control("PHOTO","close","Exit Pro") { switchTo(Mode.PHOTO) })
            }
            Mode.DOCS -> listOf(
                Control("HELP","photo","Scan to PDF") { msg("Photograph a page, then drag its four corners. Add more pages or export a PDF.") },
                Control("PHOTO","close","Exit Documents") { switchTo(Mode.PHOTO) }
            )
            Mode.PANO -> listOf(
                Control("HELP","ratio","Sweep horizontally") { msg("Hold upright. Take overlapping shots, then tap Finish.") },
                Control("PHOTO","close","Exit panorama") { switchTo(Mode.PHOTO) }
            )
            else -> listOf(
                if(flashAvailable()) Control("FLASH","flash",flashLabel(),::toggleFlash) else Control("FOCUS","focus") { showControls(false); focus(preview.width/2f,preview.height/2f) },
                Control("MODES","depth",currentMode.label.lowercase().replaceFirstChar { it.uppercase() },::modeDialog),
                Control("ZOOM","ratio",zoomText(currentZoom),::zoomDialog),
                Control("TIMER","timer",if(countdown==0) "Off" else "${countdown}s",::timerDialog),
                Control("EXPOSURE","exposure","",::exposureDialog),
                Control("STYLES","styles",captureStore.style.label,::stylesDialog),
                Control("ASPECT","ratio",effectiveRatio.label,::ratioDialog),
                Control("GRID","grid",if(gridOn) "On" else "Off",::toggleGrid),
                if(proCaps.available) Control("PRO","photo","Manual",{ switchTo(Mode.PRO) })
                else Control("FORMAT","photo","JPEG") {
                    val res=photo?.resolutionInfo?.resolution
                    msg(if(res==null) "JPEG quality 100" else word("JPEG quality 100 · %1\$d × %2\$d camera stream",res.width,res.height))
                }
            )
        }
        val rows=(list+if(horizon.supported && currentMode !in listOf(Mode.PANO,Mode.DOCS)) listOf(Control("LEVEL","ratio",if(levelEnabled) "On" else "Off",::toggleLevel)) else emptyList()).chunked(3)
        val compact=currentMode==Mode.VIDEO
        val compactCellWidth=(sheet.layoutParams.width-sheet.paddingLeft-sheet.paddingRight)*27/100
        val compactIcon=min(if(camTheme==CamTheme.GLASS) 43 else 49,
            max(28,(((sheet.layoutParams.height-dp(41))/rows.size-dp(30))/resources.displayMetrics.density).toInt()))
        rows.forEach { values ->
            val row=LinearLayout(this).apply{gravity=Gravity.CENTER;orientation=LinearLayout.HORIZONTAL}
            sheet.addView(row,LinearLayout.LayoutParams(-1,0,1f))
            values.forEach { item ->
                val cell=LinearLayout(this).apply{gravity=Gravity.CENTER; orientation=LinearLayout.VERTICAL; contentDescription="${word(item.label)} ${word(item.value)}".trim(); setOnClickListener{item.click()}}
                row.addView(cell,if(compact) LinearLayout.LayoutParams(compactCellWidth,-1) else LinearLayout.LayoutParams(0,-1,1f))
                val icon=if(compact) compactIcon else if(camTheme==CamTheme.GLASS) min(43,max(32,((sheet.layoutParams.height/resources.displayMetrics.density-48f)/(if(list.size+(if(horizon.supported) 1 else 0)>=10) 4 else 3)-28f).roundToInt())) else 49
                cell.addView(Glyph(this,item.glyph,"",true).apply { importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO },LinearLayout.LayoutParams(dp(icon),dp(icon)))
                fun compactLabel(text:String,size:Int,height:Int,color:Int):TextView = label(text,size.toFloat(),color).apply {
                    maxLines=1
                    setAutoSizeTextTypeUniformWithConfiguration(8,size,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    cell.addView(this,LinearLayout.LayoutParams(-1,dp(height)))
                }
                if(compact) {
                    compactLabel(item.label,10,17,camTheme.text).letterSpacing=if(camRtl) 0f else .05f
                    compactLabel(item.value,9,13,camTheme.muted)
                } else {
                    cell.addView(label(item.label,10f).apply{letterSpacing=if(camRtl) 0f else .05f; maxLines=2;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(-1,dp(16)))
                    if(item.value.isNotEmpty()) cell.addView(label(item.value,9f,camTheme.muted).apply{importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(-1,dp(13)))
                }
            }
        }
    }
    private fun videoSettingsDialog() {
        if(currentMode!=Mode.VIDEO || video==null || binding || recording!=null || stopping) return
        pick("Video quality & frame rate",arrayOf("Resolution","Use camera frame rate","60 fps"),-1) {
            when(it) {
                0 -> resolutionDialog()
                1 -> { videoRate=VideoRate.AVAILABLE; recheck60=false; bindCamera() }
                2 -> request60()
            }
        }
    }
    private fun resolutionDialog() {
        val list=videoQualities.keys.toList()
        if(list.isEmpty()) { msg("No selectable resolutions on this camera."); return }
        pick("Resolution",(listOf("Auto")+list.map { qualityNames.getValue(it) }).toTypedArray(),list.indexOf(videoQuality)+1) {
            val prior=videoQuality
            videoQuality=list.getOrNull(it-1)
            if(prior!=videoQuality) { recheck60=videoRate!=VideoRate.AVAILABLE; bindCamera() }
        }
    }
    private fun request60() {
        val target=targetQuality()
        if(VideoRatePolicy.native60(availableVideo(),target)!=null) {
            videoQuality=target
            videoRate=VideoRate.NATIVE_60; recheck60=false; bindCamera()
        } else show60Fallback()
    }
    private fun show60Fallback() {
        if(currentMode!=Mode.VIDEO || recording!=null || isFinishing || unsupportedDialog?.isShowing==true) return
        unsupportedDialog=android.app.AlertDialog.Builder(this).setTitle(word("Native 60 fps unavailable"))
            .setMessage(word("This camera cannot record 60 fps with the selected settings. Record at the available rate, or also export a separate 60 fps file by repeating frames. The copy will not look smoother and the original is kept."))
            .setNegativeButton(word("Use camera frame rate")) { _,_ ->
                videoRate=VideoRate.AVAILABLE; recheck60=false; refresh()
            }.setPositiveButton(word("Record and export 60 fps")) { _,_ ->
                videoRate=VideoRate.EXPORT_60; recheck60=false
                showControls(false); refresh()
            }.setNeutralButton(word("Cancel"),null).show()
    }
    private fun modeDialog() {
        val list=modes()
        pick("Camera mode",list.map { when(it) { Mode.PANO -> "Panorama"; Mode.DOCS -> "Documents"; else -> it.label.lowercase().replaceFirstChar { c -> c.uppercase() } } }.toTypedArray(),list.indexOf(currentMode)) { switchTo(list[it]) }
    }
    private fun applyPro(next:ProSettings) {
        val cam=camera ?: return
        if(currentMode!=Mode.PRO) return
        val manual=next.iso!=null||next.shutterNs!=null
        val reference=if(manual) manualReference ?: automaticExposure else null
        val generation=bindingGeneration
        val requested=runCatching {
            Camera2CameraControl.from(cam.cameraControl)
                .setCaptureRequestOptions(next.requests(proCaps,reference?.first,reference?.second))
        }.getOrElse { msg("Manual controls couldn't be applied"); return }
        pro=next; manualReference=reference; applyingPro=true; proNeedsConfirmation=false
        val sequence=++proSequence
        refresh()
        requested.addListener({
            if(generation==bindingGeneration && sequence==proSequence && !isDestroyed) {
                applyingPro=false
                proNeedsConfirmation=runCatching { requested.get() }.isFailure
                if(proNeedsConfirmation) msg("Manual settings weren't confirmed. Choose Auto to retry.")
                refresh()
            }
        },main)
    }
    private fun proKey()=cameraId?.let { "proPreset:$it" }
    private fun savedPro():ProSettings? {
        val source=proKey()?.let { camPrefs().getString(it,null) } ?: return null
        return runCatching {
            val j=org.json.JSONObject(source)
            ProSettings(j.optInt("iso",-1).takeIf { it>=0 }, j.optLong("shutter",-1).takeIf { it>=0 },
                j.optDouble("focus").takeIf { it.isFinite() && it>=0 }?.toFloat(),j.optInt("wb",-1).takeIf { it>=0 })
        }.getOrNull()
    }
    private fun proPresetDialog() {
        val key=proKey() ?: return
        val stored=savedPro()
        val options=if(stored==null) listOf("Save current settings") else listOf("Load saved settings","Replace saved settings")
        pick("Pro preset",options.toTypedArray(),-1) { i ->
            if(stored!=null && i==0) {
                val adapted=ProSettings(stored.iso?.let { proCaps.iso?.clamp(it) },stored.shutterNs?.let { proCaps.time?.clamp(it) },
                    stored.focus?.let { f -> proCaps.focusMax?.let { f.coerceIn(0f,it) } },stored.whiteBalance?.takeIf { it in proCaps.whiteBalance })
                applyPro(adapted); if(adapted!=stored) msg("Some saved settings are unavailable on this camera.")
            } else {
                if(applyingPro || proNeedsConfirmation) { msg("Apply or reset manual settings before saving a preset."); return@pick }
                val j=org.json.JSONObject().apply { put("iso",pro.iso); put("shutter",pro.shutterNs); put("focus",pro.focus?.toDouble()); put("wb",pro.whiteBalance) }
                camPrefs().edit().putString(key,j.toString()).apply(); msg("Pro preset saved for this camera.")
            }
            if(opened) fillSheet()
        }
    }
    private var proSequence=0
    private fun isoDialog() {
        val range=proCaps.iso ?: return
        val values=(listOf(range.lower,range.upper)+listOf(50,64,80,100,125,160,200,250,320,400,500,640,800,1000,1250,1600,2000,2500,3200,5000,6400,12800,25600,51200)).distinct().filter { range.contains(it) }.sorted()
        pick("ISO",(listOf("Auto")+values.map { it.toString() }).toTypedArray(),values.indexOf(pro.iso)+1) { i ->
            applyPro(pro.copy(iso=values.getOrNull(i-1))); if(opened) fillSheet()
        }
    }
    private fun shutterLabel(ns:Long):String = if(ns>=1_000_000_000L) String.format(Locale.US,"%.1f s",ns/1e9)
        else "1/${(1e9/ns).roundToInt().coerceAtLeast(1)} s"
    private fun shutterDialog() {
        val range=proCaps.time ?: return
        val values=(listOf(range.lower,range.upper,1_000_000_000L,2_000_000_000L,4_000_000_000L,8_000_000_000L)+
            listOf(8000,4000,2000,1000,500,250,125,100,60,50,30,15,8,4,2).map { 1_000_000_000L/it }).distinct().filter { range.contains(it) }.sorted()
        pick("Shutter speed",(listOf("Auto")+values.map(::shutterLabel)).toTypedArray(),values.indexOf(pro.shutterNs)+1) { i ->
            applyPro(pro.copy(shutterNs=values.getOrNull(i-1))); if(opened) fillSheet()
        }
    }
    private fun focusLabel(diopters:Float):String = if(diopters < .01f) "Infinity" else String.format(Locale.US,"%.1f D",diopters)
    private fun manualFocusDialog() {
        val max=proCaps.focusMax ?: return
        val values=listOf("Auto","Infinity","Far","Mid-range","Near","Closest")
        val positions=listOf(null,0f,max*.1f,max*.25f,max*.5f,max)
        pick("Focus distance",values.toTypedArray(),positions.indexOf(pro.focus)) { i ->
            applyPro(pro.copy(focus=positions[i])); if(opened) fillSheet()
        }
    }
    private fun whiteBalanceDialog() {
        val choices=listOf(null)+proCaps.whiteBalance
        pick("White balance",choices.map { CaptureCapabilities.whiteBalances[it] ?: "Auto" }.toTypedArray(),choices.indexOf(pro.whiteBalance)) { i ->
            applyPro(pro.copy(whiteBalance=choices[i])); if(opened) fillSheet()
        }
    }
    private fun proFormatDialog() {
        if(!rawSupported()||applyingPro) return
        pick("Photo format",arrayOf("JPEG","RAW + JPEG"),if(rawPair) 1 else 0) { i ->
            if(rawPair!=(i==1)) { rawPair=i==1; bindCamera() }
        }
    }
    private fun toggleGrid() { gridOn=!gridOn; camPrefs().edit().putBoolean("gridEnabled",gridOn).apply(); framing.grid=gridOn; refresh(); if(opened) fillSheet() }
    private fun editShortcutsDialog() {
        val settings=getPreferences(0)
        val keys=arrayOf("quickFlash","quickGrid")
        android.app.AlertDialog.Builder(this).setTitle(word("Quick controls"))
            .setMultiChoiceItems(arrayOf(word("Flash / Torch"),word("Grid")),BooleanArray(keys.size){settings.getBoolean(keys[it],true)}) { _, index, value ->
                settings.edit().putBoolean(keys[index],value).apply()
            }.setPositiveButton(word("Done")) { _,_ -> showControls(false) }.show()
    }
    private fun pick(title:String,values:Array<String>,current:Int,chosen:(Int)->Unit) {
        android.app.AlertDialog.Builder(this).setTitle(word(title)).setSingleChoiceItems(values.map { word(it) }.toTypedArray(),current) { dialog,index -> dialog.dismiss(); chosen(index) }.setNegativeButton(word("Cancel"),null).show()
    }
    private fun timerDialog() {
        val values=listOf(0,3,5,10)
        pick("Timer",arrayOf("Off","3 seconds","5 seconds","10 seconds"),values.indexOf(countdown)) { countdown=values[it]; fillSheet() }
    }
    private fun ratioDialog() {
        val r=aspectValues
        pick("Aspect ratio",r.map{it.label}.toTypedArray(),r.indexOf(effectiveRatio)) { i ->
            if(ratio!=r[i]) { ratio=r[i]; rememberCamera(); if(currentMode==Mode.VIDEO) recheck60=videoRate!=VideoRate.AVAILABLE; bindCamera(); fillSheet() }
        }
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
            apply={ c.cameraControl.setExposureCompensationIndex(it+range.lower) })
    }
    private fun zoomDialog() {
        val z=camera?.cameraInfo?.zoomState?.value?:return
        val low=z.minZoomRatio; val max=z.maxZoomRatio
        if(max-low<.05f) { msg("Zoom unavailable on this camera");return }
        val span=ln(max/low)
        fun value(step:Int)=low*exp(span*step/100f)
        slider("Zoom",100,(100*ln(currentZoom.coerceIn(low,max)/low)/span).roundToInt(),{zoomText(value(it))},true){zoom(value(it))}
    }
    private fun slider(title:String,max:Int,initial:Int,format:(Int)->String,showHaptics:Boolean=false,apply:(Int)->Unit) {
        val box=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(20),dp(14),dp(20),dp(6)) }
        val text=label(format(initial),15f); box.addView(text,LinearLayout.LayoutParams(-1,dp(29)))
        val seek=SeekBar(this).apply { this.max=max; progress=initial }
        box.addView(seek,LinearLayout.LayoutParams(-1,dp(45)))
        seek.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(v:SeekBar,p:Int,fromUser:Boolean) { text.text=word(format(p)); if(fromUser) apply(p) }
            override fun onStartTrackingTouch(v:SeekBar) {}
            override fun onStopTrackingTouch(v:SeekBar) {}
        })
        if(showHaptics) box.addView(CheckBox(this).apply {
            this.text=word("Zoom mark vibration"); isChecked=zoomHaptics
            setOnCheckedChangeListener { _, checked ->
                zoomHaptics=checked
                getPreferences(0).edit().putBoolean("zoomHaptics",checked).apply()
            }
        },LinearLayout.LayoutParams(-1,dp(48)))
        android.app.AlertDialog.Builder(this).setTitle(word(title)).setView(box).setPositiveButton(word("Done"),null).setOnDismissListener{if(opened) fillSheet()}.show()
    }
    private fun pressShutter() {
        if(ticks>0){ticks=0;refresh();return}
        if(taking||burst!=null||stopping||binding||applyingPro) return
        if(currentMode==Mode.PRO&&proNeedsConfirmation){ msg("Reset the manual settings before capturing"); return }
        if(recording!=null){stopRecording();return}
        if(opened) showControls(false)
        if(currentMode==Mode.DOCS){ captureDocumentPage(); return }
        if(Build.VERSION.SDK_INT<=28 && !allowed(Manifest.permission.WRITE_EXTERNAL_STORAGE) && !getPreferences(0).getBoolean("asked_storage",false)) {
            getPreferences(0).edit().putBoolean("asked_storage",true).apply()
            storagePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        if(currentMode==Mode.PANO) {
            capturePanoramaFrame(); return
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
    private fun canBurst() = currentMode==Mode.PHOTO && photo!=null && !isDestroyed && !taking && !binding &&
        ticks==0 && burst==null && !opened && viewer==null && dialValue==null

    private fun startBurst():Boolean {
        val capture=photo ?: return false
        if(!canBurst()) return false
        // A held shutter is immediate. The timer still applies to a normal tap.
        val session=BurstSession(captureStore.bursts.createId(),capture,captureStore.style,lens==CameraSelector.LENS_FACING_FRONT)
        burst=session; refresh(); nextBurstFrame(session)
        return true
    }

    private fun releaseBurst() { burst?.held=false }

    private fun nextBurstFrame(session:BurstSession) {
        if(burst!==session) return
        if(!session.held||session.error||session.count>=BurstStore.LIMIT||isFinishing||isDestroyed||
            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)||photo!==session.capture) {
            finishBurst(session); return
        }
        val raw=runCatching { File.createTempFile("burst_capture_",".jpg",cacheDir) }.getOrElse {
            session.error=true; finishBurst(session); return
        }
        val ordinal=session.count+1
        val metadata=ImageCapture.Metadata().apply { isReversedHorizontal=session.mirrored }
        val out=ImageCapture.OutputFileOptions.Builder(raw).setMetadata(metadata).build()
        try {
            session.capture.takePicture(out,main,object:ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result:ImageCapture.OutputFileResults) {
                    io.execute {
                        val saved=runCatching { captureStore.saveBurstFrame(session.id,ordinal,raw,session.style) }
                        raw.delete()
                        runOnUiThread {
                            if(burst!==session) return@runOnUiThread
                            saved.onSuccess { fallback -> session.count++; session.styleFallback=session.styleFallback||fallback }
                                .onFailure { Log.w("icam","Couldn't save burst frame",it); session.error=true }
                            if(!isDestroyed) refresh()
                            nextBurstFrame(session)
                        }
                    }
                }
                override fun onError(e:ImageCaptureException) {
                    raw.delete(); session.error=true; Log.w("icam","Burst capture failed",e); finishBurst(session)
                }
            })
        } catch(e:Exception) {
            raw.delete(); session.error=true; Log.w("icam","Couldn't start burst frame",e); finishBurst(session)
        }
    }

    private fun finishBurst(session:BurstSession) {
        if(burst!==session) return
        burst=null
        if(isDestroyed||isFinishing) return
        val summary=when {
            session.count==0 && session.error -> "Couldn't save a burst photo"
            session.count==0 -> ""
            session.error -> word("Burst stopped. %d photos saved in Recent captures.",session.count)
            session.styleFallback -> word("%d burst photos saved. Some used original colors.",session.count)
            else -> word("%d photos saved in one burst",session.count)
        }
        info.setTextColor(WHITE); refresh(); updateThumbnail()
        if(summary.isNotEmpty()) msg(summary)
    }

    private fun takePhoto() {
        val capture=photo?:return
        if(taking||isDestroyed) return
        if(currentMode==Mode.PRO && rawPair) { takeRawPair(capture); return }
        val temp=runCatching{File.createTempFile(if(softwarePortrait()) "portrait_review_" else "capture_",".jpg",cacheDir)}.getOrElse{msg("Can't create photo file");return}
        taking=true; refresh()
        val style=if(currentMode==Mode.PRO) PhotoStyle.ORIGINAL else captureStore.style
        val peoplePortrait=softwarePortrait()
        val metadata=ImageCapture.Metadata().apply { isReversedHorizontal = lens==CameraSelector.LENS_FACING_FRONT }
        val out=ImageCapture.OutputFileOptions.Builder(temp).setMetadata(metadata).build()
        capture.takePicture(out,main,object:ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result:ImageCapture.OutputFileResults) {
                val veil=View(this@CameraActivity).apply { setBackgroundColor(0xBB080808.toInt()) }
                if(!isDestroyed) { root.addView(veil,FrameLayout.LayoutParams(-1,-1)); veil.animate().alpha(0f).setDuration(155).withEndAction {root.removeView(veil)}.start() }
                if(isDestroyed) { temp.delete(); return }
                if(peoplePortrait) openPortraitReview(temp,style) else store(temp,false,style)
            }
            override fun onError(e:ImageCaptureException) { temp.delete(); taking=false; refresh(); Log.e("icam","Photo capture failed",e); msg("Photo couldn't be captured") }
        })
    }
    private fun takeRawPair(capture:ImageCapture) {
        val jpg=runCatching { File.createTempFile("raw_pair_",".jpg",cacheDir) }.getOrElse { msg("Can't create photo files"); return }
        val dng=runCatching { File.createTempFile("raw_pair_",".dng",cacheDir) }.getOrElse { jpg.delete(); msg("Can't create photo files"); return }
        taking=true; refresh()
        val raw=ImageCapture.OutputFileOptions.Builder(dng).build()
        val jpeg=ImageCapture.OutputFileOptions.Builder(jpg)
            .setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal=lens==CameraSelector.LENS_FACING_FRONT }).build()
        var finished=false
        val formats=mutableSetOf<Int>()
        val timeout=Runnable {
            if(!finished) {
                finished=true; jpg.delete(); dng.delete(); taking=false
                if(!isDestroyed) { refresh(); msg("RAW + JPEG capture timed out. No files were saved.") }
            }
        }
        val callback=object:ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result:ImageCapture.OutputFileResults) {
                if(finished) { jpg.delete(); dng.delete(); return }
                formats.add(result.imageFormat)
                if(ImageFormat.RAW_SENSOR in formats && ImageFormat.JPEG in formats) {
                    finished=true; ui.removeCallbacks(timeout)
                    io.execute {
                        val saved=runCatching { captureStore.savePair(jpg,dng) }
                        jpg.delete(); dng.delete()
                        runOnUiThread {
                            taking=false
                            if(!isDestroyed) {
                                refresh(); updateThumbnail()
                                saved.onSuccess { msg(if(it.publicFile) "RAW + JPEG saved" else "RAW + JPEG saved in Recent captures") }
                                    .onFailure { Log.e("icam","RAW pair save failed",it); msg("RAW + JPEG couldn't be saved") }
                            }
                        }
                    }
                }
            }
            override fun onError(e:ImageCaptureException) {
                ui.removeCallbacks(timeout); jpg.delete(); dng.delete()
                if(finished) return
                finished=true; taking=false
                if(!isDestroyed) { refresh(); Log.e("icam","RAW pair capture failed",e); msg("RAW + JPEG couldn't be captured") }
            }
        }
        try {
            ui.postDelayed(timeout,max(15_000L,(pro.shutterNs ?: manualReference?.second ?: 0L)/1_000_000L + 9_000))
            capture.takePicture(raw,jpeg,main,callback)
        } catch(e:Exception) {
            ui.removeCallbacks(timeout); jpg.delete(); dng.delete(); finished=true; taking=false
            Log.e("icam","Unable to start RAW capture",e); revokeRaw(); bindCamera()
        }
    }
    private fun captureDocumentPage() {
        val capture=photo ?: return
        if(taking||docPages.size>=DocumentScan.PAGE_LIMIT) return
        val raw=runCatching { File.createTempFile("scan_input_",".jpg",cacheDir) }.getOrElse { msg("Can't create scan file"); return }
        taking=true; refresh()
        val out=ImageCapture.OutputFileOptions.Builder(raw).build()
        try {
            capture.takePicture(out,main,object:ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result:ImageCapture.OutputFileResults) {
                    if(isDestroyed) { raw.delete(); return }
                    openDocReview(raw)
                }
                override fun onError(e:ImageCaptureException) {
                    raw.delete(); taking=false
                    if(!isDestroyed) { refresh(); msg("Couldn't photograph the page") }
                    Log.w("icam","Document frame capture failed",e)
                }
            })
        } catch(e:Exception) { raw.delete(); taking=false; refresh(); msg("Couldn't photograph the page") }
    }
    private fun openDocReview(source:File) {
        val view=DocumentReview(this,::addDocPage,::closeDocReview)
        val session=DocSession(view); docReview=session
        hideCameraFromAccessibility()
        view.setSafePadding(cutoutTop,cutoutBottom)
        root.addView(view,FrameLayout.LayoutParams(-1,-1)); view.requestFocus()
        io.execute {
            val opened=runCatching { DocumentScan.load(source) }
            source.delete()
            runOnUiThread {
                if(isDestroyed||docReview!==session) { opened.getOrNull()?.recycle(); return@runOnUiThread }
                opened.onSuccess { session.bitmap=it; view.showPage(it) }.onFailure {
                    Log.w("icam","Couldn't open document frame",it)
                    view.update("Couldn't open this page. Retake the photo.",false)
                }
            }
        }
    }
    private fun closeDocReview() {
        val session=docReview ?: return
        if(session.adding) return
        docReview=null; root.removeView(session.view); restoreCameraAccessibility()
        taking=false; refresh()
    }
    private fun addDocPage(corners:FloatArray) {
        val session=docReview ?: return
        val bitmap=session.bitmap ?: return
        if(session.adding||!DocumentScan.valid(corners)) return
        session.adding=true; session.view.update("Straightening page…",false,true)
        io.execute {
            var temp:File?=null
            val page=runCatching {
                File.createTempFile("scan_page_",".jpg",cacheDir).also { temp=it; DocumentScan.straighten(bitmap,corners,it) }
            }
            if(page.isFailure) temp?.delete()
            runOnUiThread {
                if(isDestroyed||docReview!==session) { page.getOrNull()?.delete(); return@runOnUiThread }
                session.adding=false
                page.onSuccess {
                    docPages.add(it); closeDocReview()
                    msg(if(docPages.size==1) "Page added" else word("Page %d added",docPages.size))
                }.onFailure {
                    Log.w("icam","Couldn't straighten page",it)
                    session.view.update("Couldn't straighten this page. Adjust the corners or retake the photo.",true)
                }
            }
        }
    }
    private fun confirmDiscardDocuments() {
        if(docPages.isEmpty()||docWriting||taking) return
        android.app.AlertDialog.Builder(this).setTitle(word("Discard this scan?"))
            .setMessage(word("The pages in this scan haven't been saved as a PDF."))
            .setNegativeButton(word("Keep scanning"),null)
            .setPositiveButton(word("Discard")) { _,_ -> clearDocumentPages(); refresh() }.show()
    }
    private fun clearDocumentPages() {
        val old=docPages.toList(); docPages.clear(); io.execute { old.forEach { it.delete() } }
    }
    private fun exportDocuments() {
        if(docPages.isEmpty()||taking||docWriting) return
        val pages=docPages.toList()
        taking=true; docWriting=true; refresh()
        io.execute {
            var made:File?=null
            val result=runCatching {
                File.createTempFile("scan_pdf_",".pdf",cacheDir).also { made=it; DocumentScan.export(pages,it) }
            }
            if(result.isFailure) made?.delete()
            runOnUiThread {
                if(isDestroyed) { result.getOrNull()?.delete(); return@runOnUiThread }
                result.onSuccess { out ->
                    stagedPdf=out
                    val name="icam-scan-"+SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(Date())+".pdf"
                    runCatching { pdfTarget.launch(name) }.onFailure { writeDocumentTarget(null); msg("No PDF file picker is available") }
                }.onFailure {
                    taking=false; docWriting=false; refresh()
                    Log.w("icam","Couldn't export PDF",it); msg("Couldn't prepare the PDF. Your pages are still here.")
                }
            }
        }
    }
    private fun writeDocumentTarget(uri:Uri?) {
        val ready=stagedPdf ?: return
        stagedPdf=null
        if(uri==null) {
            io.execute { ready.delete() }
            taking=false; docWriting=false; refresh(); return
        }
        io.execute {
            val result=runCatching {
                val stream=contentResolver.openOutputStream(uri,"w") ?: throw IOException("No PDF output stream")
                stream.use { out -> ready.inputStream().use { it.copyTo(out) } }
            }
            ready.delete()
            runOnUiThread {
                if(isDestroyed) return@runOnUiThread
                taking=false; docWriting=false
                result.onSuccess { clearDocumentPages(); msg("Document PDF saved") }.onFailure {
                    Log.w("icam","Couldn't write chosen PDF file",it); msg("Couldn't save PDF there. Your pages are still here.")
                }
                refresh()
            }
        }
    }
    private fun capturePanoramaFrame() {
        val capture=photo ?: return
        if(physicalRotation!=Surface.ROTATION_0) { msg("Hold the phone upright to capture a panorama frame"); return }
        if(panoCount>=Panorama.LIMIT) { finishPanorama(); return }
        val sequence=pano ?: Panorama(panoFov).also { pano=it; panoCount=0 }
        val temp=runCatching { File.createTempFile("pano_frame_",".jpg",cacheDir) }.getOrElse { cancelPanorama(); msg("Can't create panorama frame"); return }
        taking=true; refresh()
        val target=ImageCapture.OutputFileOptions.Builder(temp)
            .setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal=lens==CameraSelector.LENS_FACING_FRONT }).build()
        capture.takePicture(target,main,object:ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result:ImageCapture.OutputFileResults) {
                if(pano!==sequence||isDestroyed) { temp.delete(); taking=false; if(!isDestroyed) refresh(); return }
                io.execute {
                    val appended=runCatching { sequence.append(temp) }
                    temp.delete()
                    runOnUiThread {
                        taking=false
                        if(isDestroyed) return@runOnUiThread
                        if(pano===sequence) appended.onSuccess { panoCount=it }.onFailure {
                            msg(if(it is java.io.IOException) (it.message ?: "Try another frame") else "Panorama frame couldn't be processed")
                        }
                        refresh()
                    }
                }
            }
            override fun onError(e:ImageCaptureException) {
                temp.delete(); taking=false
                if(!isDestroyed) { refresh(); msg("Couldn't capture this frame. Try again.") }
            }
        })
    }
    private fun finishPanorama() {
        val sequence=pano ?: return
        if(panoCount<2||taking) return
        pano=null; panoCount=0; taking=true; refresh()
        io.execute {
            var tmp:File?=null
            val result=runCatching {
                val file=File.createTempFile("panorama_",".jpg",cacheDir).also { tmp=it }
                sequence.finish(file)
                captureStore.save(file,false,PhotoStyle.ORIGINAL)
            }
            tmp?.delete(); sequence.clear()
            runOnUiThread {
                taking=false
                if(!isDestroyed) {
                    refresh(); updateThumbnail()
                    result.onSuccess { msg(if(it.publicFile) "Panorama saved" else "Panorama saved in Recent captures") }
                        .onFailure { Log.e("icam","Panorama save failed",it); msg("Panorama couldn't be saved") }
                }
            }
        }
    }
    private fun cancelPanorama() {
        val session=pano ?: return
        pano=null; panoCount=0; io.execute { session.clear() }; refresh()
    }
    @android.annotation.SuppressLint("MissingPermission")
    private fun beginRecording() {
        val useCase=video?:return
        if(recording!=null||stopping||isDestroyed) return
        val f=runCatching{File.createTempFile("capture_",".mp4",cacheDir)}.getOrElse{msg("Can't create video file");return}
        useCase.targetRotation=if(uprightWide) Surface.ROTATION_0 else physicalRotation
        val preset=activeVideo
        val framed=effectiveRatio.value!=null
        val duplicate=videoRate==VideoRate.EXPORT_60
        if(duplicate && exportRunning.get()) { f.delete(); msg("Wait for the current 60 fps export to finish."); return }
        val cameraForVideo=cameraId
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
                        if(!event.hasError() || (event.error==VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE && f.length()>512L)) store(f,true,PhotoStyle.ORIGINAL,preset,cameraForVideo,framed,duplicate)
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
        stopping=true; info.text=word("Saving"); r.stop(); refresh()
    }
    private fun hideCameraFromAccessibility() {
        sceneryAccessibility=ArrayList((0 until root.childCount).map { root.getChildAt(it).let { v -> v to v.importantForAccessibility } })
        sceneryAccessibility.forEach { (view,_) -> view.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    }
    private fun restoreCameraAccessibility() {
        sceneryAccessibility.forEach { (view,value) -> view.importantForAccessibility=value }
        sceneryAccessibility.clear()
    }
    private fun openPortraitReview(file:File,style:PhotoStyle) {
        val view=PortraitReview(this,portraitStrength,::onPortraitStrength,::savePortrait,::closePortraitReview)
        val session=ReviewSession(file,style,portraitStrength,view)
        review=session
        focusLockLabel.visibility=View.GONE; updateHorizon()
        hideCameraFromAccessibility()
        view.setSafePadding(cutoutTop,cutoutBottom); view.showStyle(style)
        root.addView(view,FrameLayout.LayoutParams(-1,-1)); view.requestFocus()
        io.execute {
            val result=runCatching { portraitRenderer.prepare(file) }
            runOnUiThread {
                if(isDestroyed||review!==session) return@runOnUiThread
                result.onSuccess { draft ->
                    session.draft=draft
                    if(!draft.adjustable) { session.strength=0; view.select(0) }
                    session.note=draft.note ?: "Move the slider to compare the background."
                    view.update(session.note,draft.adjustable,false)
                    queuePortraitPreview(session)
                }.onFailure {
                    Log.w("icam","Portrait preview failed",it)
                    session.strength=0; view.select(0)
                    view.update("Preview unavailable. You can retake or save without blur.",false,true)
                }
            }
        }
    }
    private fun onPortraitStrength(strength:Int) {
        val session=review ?: return
        if(session.saving||session.draft?.adjustable!=true) return
        session.strength=strength.coerceIn(0,100)
        session.view.update(session.note,true,false)
        queuePortraitPreview(session)
    }
    private fun queuePortraitPreview(session:ReviewSession) {
        val draft=session.draft ?: return
        if(session.pending||session.saving) return
        session.pending=true
        val strength=session.strength
        io.execute {
            val frame=runCatching { portraitRenderer.preview(draft,strength) }
            runOnUiThread {
                session.pending=false
                if(review!==session||isDestroyed) return@runOnUiThread
                if(session.strength!=strength) { queuePortraitPreview(session); return@runOnUiThread }
                frame.onSuccess {
                    session.view.showBitmap(it)
                    session.view.update(session.note,draft.adjustable,true)
                }.onFailure {
                    Log.w("icam","Portrait preview failed",it)
                    if(strength!=0) {
                        session.strength=0; session.view.select(0)
                        session.note="Preview couldn't apply that amount. Try a lower strength or save without blur."
                        queuePortraitPreview(session)
                    } else session.view.update("Preview unavailable. You can retake or save without blur.",false,true)
                }
            }
        }
    }
    private fun closePortraitReview() {
        val session=review ?: return
        if(session.saving) return
        review=null; root.removeView(session.view); restoreCameraAccessibility()
        io.execute { session.source.delete() }
        taking=false; refresh()
    }
    private fun savePortrait() {
        val session=review ?: return
        if(session.saving||session.pending) return
        session.saving=true; session.view.working()
        val strength=session.strength
        io.execute {
            var processed:File?=null
            val result=runCatching {
                val selected=if(strength==0) session.source else {
                    File.createTempFile("portrait_",".jpg",cacheDir).also {
                        processed=it; portraitRenderer.render(checkNotNull(session.draft),session.source,it,strength)
                    }
                }
                captureStore.save(selected,false,session.style)
            }
            processed?.delete()
            if(result.isSuccess||isDestroyed) session.source.delete()
            runOnUiThread {
                if(isDestroyed||review!==session) return@runOnUiThread
                session.saving=false
                result.onSuccess {
                    if(session.draft?.adjustable==true) {
                        portraitStrength=strength; getPreferences(0).edit().putInt("portraitStrength",strength).apply()
                    }
                    closePortraitReview(); updateThumbnail()
                    msg(if(it.plainFallback) "Portrait saved without the selected color style." else if(it.publicFile) "Portrait saved" else "Portrait saved in Recent captures")
                }.onFailure {
                    Log.w("icam","Could not save portrait",it)
                    session.view.update(if(strength==0) "Photo couldn't be saved. Check storage and try again." else
                        "Couldn't save with blur. Try again, lower the strength, or choose Off.",session.draft?.adjustable==true,true)
                }
            }
        }
    }
    private fun store(file:File,isVideo:Boolean,style:PhotoStyle,preset:VideoChoice?=null,forCamera:String?=null, framed:Boolean=false,duplicate:Boolean=false) {
        val shouldExport=duplicate && exportRunning.compareAndSet(false,true)
        io.execute {
            val mismatch=if(preset==null) null else videoMismatch(file,preset,framed)
            val result=runCatching { captureStore.save(file,isVideo,style) }
            if(!shouldExport || result.isFailure) file.delete()
            if(shouldExport && result.isSuccess) export60(file)
            runOnUiThread {
                if(shouldExport && result.isFailure) exportRunning.set(false)
                if(!isVideo) taking=false
                if(isDestroyed) return@runOnUiThread
                info.setTextColor(WHITE); refresh(); updateThumbnail()
                result.onFailure { Log.e("icam","Saving failed",it); msg("Capture couldn't be saved") }
                result.onSuccess {
                    if(it.plainFallback) msg("Saved original. Not enough memory to apply the style at full resolution.")
                    else if(!it.publicFile) msg("Saved in Recent captures")
                    if(mismatch!=null && forCamera!=null && preset!=null) {
                        disabledVideo.add(forCamera to preset)
                        if(preset.fps==60) { videoRate=VideoRate.AVAILABLE; recheck60=true }
                        msg(mismatch)
                        if(currentMode==Mode.VIDEO && cameraId==forCamera && activeVideo==preset && recording==null) bindCamera()
                    }
                }
            }
        }
    }
    private fun export60(source:File) {
        runOnUiThread { if(!isDestroyed) msg("Original saved. Exporting a separate 60 fps copy…") }
        exportExecutor.execute {
            var output:File?=null
            val run=runCatching {
                val copy=File.createTempFile("icam_export60_",".mp4",cacheDir).also { output=it }
                VideoSixtyExport.transcode(source,copy)
                captureStore.save(copy,true,PhotoStyle.ORIGINAL,videoExport60=true)
            }
            output?.delete(); source.delete()
            runOnUiThread {
                exportRunning.set(false)
                if(!isDestroyed) {
                    msg(if(run.isSuccess) "60 fps copy saved. Original kept." else "Couldn't export 60 fps. The original is saved.")
                    if(run.isSuccess) updateThumbnail() else Log.w("icam","60 fps export failed",run.exceptionOrNull())
                }
            }
        }
    }
    private fun videoMismatch(file:File,preset:VideoChoice,framed:Boolean):String? {
        val reader=MediaExtractor()
        return try {
            reader.setDataSource(file.absolutePath)
            val stream=(0 until reader.trackCount).firstOrNull { reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true } ?: return null
            val f=reader.getTrackFormat(stream)
            val width=f.getInteger(MediaFormat.KEY_WIDTH); val height=f.getInteger(MediaFormat.KEY_HEIGHT)
            if(!framed && !((width==preset.size.width && height==preset.size.height)||(height==preset.size.width && width==preset.size.height)))
                return word("Saved at %1\$d×%2\$d; %3\$s wasn't available.",width,height,preset.label)
            reader.selectTrack(stream)
            val first=reader.sampleTime
            var minUs=first; var maxUs=first; var samples=0
            while(reader.sampleTime>=0 && samples<240 && maxUs-minUs<3_500_000) {
                minUs=min(minUs,reader.sampleTime); maxUs=max(maxUs,reader.sampleTime)
                samples++; if(!reader.advance()) break
            }
            val seconds=(maxUs-minUs)/1_000_000.0
            if(seconds<1.2 || samples<2) return null
            val actual=((samples-1)/seconds).roundToInt()
            if(abs(actual-preset.fps)>max(3,preset.fps/12)) word("Video saved at about %1\$d fps. %2\$d fps wasn't reached.",actual,preset.fps) else null
        } catch(e:Exception) { Log.w("icam","Couldn't inspect recording",e); null }
        finally { reader.release() }
    }
    private fun updateThumbnail() {
        val item=captureStore.galleryItems().firstOrNull() ?: run { thumb.setImageDrawable(null); return }
        io.execute {
            val small=runCatching { captureStore.bitmap(item,dp(64)) }.getOrNull()
            runOnUiThread {
                if(!isDestroyed && captureStore.galleryItems().firstOrNull()?.uri==item.uri) thumb.setImageBitmap(small)
                else small?.recycle()
            }
        }
    }
    private fun openViewer() {
        val items=captureStore.galleryItems()
        if(items.isEmpty()) { msg("No captures yet");return }
        showControls(false)
        closeViewer()
        val panel=GalleryView(this,captureStore,items,{closeViewer()},{if(!isDestroyed) updateThumbnail()})
        viewer=panel
        hideCameraFromAccessibility()
        root.addView(panel,FrameLayout.LayoutParams(-1,-1)); panel.requestFocus()
    }
    private fun closeViewer() { val v=viewer?:return; (v as? GalleryView)?.release(); root.removeView(v); viewer=null; restoreCameraAccessibility() }
    override fun onKeyDown(keyCode:Int,event:KeyEvent?):Boolean {
        if(viewer==null && (keyCode==KeyEvent.KEYCODE_VOLUME_UP||keyCode==KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if(event?.repeatCount==0) pressShutter()
            return true
        }
        return super.onKeyDown(keyCode,event)
    }
}
