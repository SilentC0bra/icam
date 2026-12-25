package app.icam.camera

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.camera.video.Quality
import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29],qualifiers="w400dp-h866dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class Icam5Test {
    private val dir=File(System.getProperty("java.io.tmpdir"),"icam5-pixels").apply { mkdirs() }
    private fun render(v:View,name:String,w:Int=400,h:Int=866):Bitmap {
        v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY))
        v.layout(0,0,w,h)
        v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY))
        v.layout(0,0,w,h)
        val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bitmap)); File(dir,"$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        return bitmap
    }
    @Suppress("UNCHECKED_CAST") private fun <T> field(a:Any,name:String):T = a.javaClass.getDeclaredField(name).apply { isAccessible=true }.get(a) as T
    private fun enumField(a:Any,name:String,key:String) { a.javaClass.getDeclaredField(name).apply { isAccessible=true; set(a,checkNotNull(type.enumConstants).first { (it as Enum<*>).name==key }) } }
    private fun arrange(a:CameraActivity) { a.javaClass.getDeclaredMethod("arrange",Boolean::class.javaPrimitiveType).apply { isAccessible=true }.invoke(a,true) }
    private fun refresh(a:CameraActivity) { a.javaClass.getDeclaredMethod("refresh").apply { isAccessible=true }.invoke(a) }
    private fun hideHints(a:CameraActivity) { field<View>(a,"hint").visibility=View.GONE }
    private fun descendants(view:View):List<View> = if(view is ViewGroup) listOf(view)+(0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else listOf(view)

    @Test fun cameraFramingAndPixels() {
        val controller=Robolectric.buildActivity(CameraActivity::class.java).create().start().resume().visible()
        val activity=controller.get(); val root=field<View>(activity,"root")
        val preview=field<View>(activity,"preview"); val shutter=field<View>(activity,"shutter"); val zoom=field<View>(activity,"zoomRow")
        hideHints(activity); preview.setBackgroundColor(Color.rgb(110,120,131))
        render(root,"photo-native"); val shutterBounds=Rect(shutter.left,shutter.top,shutter.right,shutter.bottom)
        val dial=field<View>(activity,"zoomDial")
        for((mode,ratio,widthHeight) in listOf(Triple("PHOTO","NATIVE",.75f),Triple("PHOTO","SQUARE",1f),
            Triple("PHOTO","WIDE",9f/16f),Triple("PHOTO","UPRIGHT_WIDE",16f/9f),Triple("VIDEO","UPRIGHT_WIDE",16f/9f),Triple("VIDEO","STANDARD",.75f),Triple("PRO","SQUARE",1f))) {
            enumField(activity,"ratio",ratio); enumField(activity,"currentMode",mode); arrange(activity); refresh(activity)
            render(root,"${mode.lowercase()}-${ratio.lowercase()}")
            assertEquals(shutterBounds,Rect(shutter.left,shutter.top,shutter.right,shutter.bottom))
            assertTrue(preview.width>=385)
            if(mode=="PHOTO") {
                assertEquals(when(ratio) { "NATIVE","STANDARD" -> 24; "WIDE" -> 17; else -> 4 },shutter.top-zoom.bottom)
                assertEquals(16,shutter.top-dial.bottom)
                assertTrue(dial.bottom<=field<View>(activity,"exposure").top && dial.bottom<=field<View>(activity,"controls").top)
                assertTrue((dial as ZoomDial).dockValueToStrip)
            } else {
                assertEquals(17,shutter.top-zoom.bottom)
                assertEquals(8,shutter.top-dial.bottom)
            }
            assertTrue(shutter.bottom+12<=field<View>(activity,"bar").top)
            if(ratio=="WIDE") assertTrue(preview.bottom>shutter.top)
            assertTrue(abs(widthHeight-preview.width.toFloat()/preview.height)<.012f)
        }
        controller.pause().stop().destroy()
    }
    @Test fun verticalWidePhotoAndPortraitAlwaysShareThePresetRow() {
        val controller=Robolectric.buildActivity(CameraActivity::class.java).setup()
        val activity=controller.get(); val root=field<View>(activity,"root")
        val shutter=field<View>(activity,"shutter"); val zoom=field<View>(activity,"zoomRow")
        enumField(activity,"ratio","WIDE")
        for((w,h) in listOf(320 to 640,400 to 866,480 to 1040)) {
            enumField(activity,"currentMode","PHOTO"); render(root,"v6-layout-$w",w,h)
            arrange(activity); render(root,"v6-photo-wide-$w",w,h)
            val photoGap=shutter.top-zoom.bottom
            val photoY=zoom.top
            enumField(activity,"currentMode","PORTRAIT"); arrange(activity); render(root,"v6-portrait-wide-$w",w,h)
            assertTrue(photoGap>0)
            assertEquals(photoGap,shutter.top-zoom.bottom)
            assertEquals(photoY,zoom.top)
        }
        controller.pause().stop().destroy()
    }

    @Test fun liquidGlassZoomAndExpandedViewfinderPixels() {
        val base=Robolectric.buildActivity(Activity::class.java).setup().get()
        base.camPrefs().edit().putString("appearance","GLASS").putString("language","en").commit()
        val controller=Robolectric.buildActivity(CameraActivity::class.java).create().start().resume().visible()
        val activity=controller.get(); val root=field<View>(activity,"root")
        val preview=field<View>(activity,"preview"); val zoom=field<ZoomStrip>(activity,"zoomRow")
        val gradient=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF8D6245.toInt(),0xFF8AABA1.toInt(),0xFF262637.toInt(),0xFFDBA866.toInt()))
        preview.background=gradient
        fun fakeZoom() {
            zoom.visibility=View.VISIBLE; zoom.removeAllViews()
            listOf(".5","1×","2","5").forEachIndexed { index,text ->
                val label=activity.label(text,13f)
                label.styleZoomPreset(index==1); zoom.addView(label, android.widget.LinearLayout.LayoutParams(42,-1))
            }
        }
        render(root,"glass-before-layout"); hideHints(activity)
        enumField(activity,"currentMode","VIDEO"); enumField(activity,"ratio","WIDE"); arrange(activity); refresh(activity); fakeZoom()
        val rendered=render(root,"glass-video-expanded")
        assertTrue(preview.width>=385 && preview.height>=680)
        assertTrue(zoom.bottom<=field<View>(activity,"shutter").top)
        val backing=Bitmap.createBitmap(200,65,Bitmap.Config.ARGB_8888)
        val c=Canvas(backing); c.drawColor(Color.RED); c.save(); c.clipRect(100,0,200,65); c.drawColor(Color.BLUE); c.restore()
        zoom.layout(0,0,zoom.width,zoom.height); zoom.draw(c)
        assertTrue(Color.red(backing.getPixel(12,16))>Color.blue(backing.getPixel(12,16)))
        assertTrue(Color.blue(backing.getPixel(151,16))>Color.red(backing.getPixel(151,16)))
        assertTrue(rendered.width==400)
        val open=activity.javaClass.getDeclaredMethod("showControls",Boolean::class.javaPrimitiveType).apply { isAccessible=true }
        open.invoke(activity,true); render(root,"glass-controls-expanded")
        open.invoke(activity,false); enumField(activity,"currentMode","PHOTO"); enumField(activity,"ratio","UPRIGHT_WIDE"); arrange(activity); refresh(activity); fakeZoom()
        render(root,"glass-upright-landscape")
        assertEquals(400,preview.width); assertEquals(225,preview.height)
        controller.pause().stop().destroy()
    }
    @Test fun fourThreeReadoutIsOneSurfaceAndTheViewfinderClearsTheShutter() {
        val base=Robolectric.buildActivity(Activity::class.java).setup().get()
        base.camPrefs().edit().putString("appearance",CamTheme.GLASS.name).putString("language","en").commit()
        val controller=Robolectric.buildActivity(CameraActivity::class.java).create().start().resume().visible()
        val a=controller.get(); val root=field<View>(a,"root")
        val dial=field<ZoomDial>(a,"zoomDial"); val shutter=field<View>(a,"shutter")
        val preview=field<View>(a,"preview"); val presets=field<ZoomStrip>(a,"zoomRow")
        hideHints(a); render(root,"four-three-initial")
        preview.setBackgroundColor(Color.rgb(90,104,124))
        shutter.isEnabled=true
        for(mode in listOf("PHOTO","PORTRAIT","VIDEO")) for(ratio in listOf("STANDARD","WIDE")) {
            enumField(a,"currentMode",mode); enumField(a,"ratio",ratio); arrange(a)
            val dock=ratio=="STANDARD" && mode!="VIDEO"
            presets.visibility=View.VISIBLE
            presets.removeAllViews()
            listOf("1","2","5×").forEachIndexed { i,text ->
                val chip=a.label(text,13f); chip.styleZoomPreset(i==2)
                presets.addView(chip,android.widget.LinearLayout.LayoutParams(42,-1))
            }
            dial.visibility=View.INVISIBLE
            render(root,"${mode.lowercase()}-${ratio.lowercase()}-presets")
            assertEquals(if(dock) 24 else if(mode=="PHOTO" && ratio!="WIDE") 4 else 17,shutter.top-presets.bottom)
            if(!dock && mode!="PHOTO") continue
            assertTrue(dial.dockValueToStrip)
            if(dock) {
                assertEquals(400,preview.width); assertEquals(533,preview.height)
                assertEquals(dial.bottom,preview.bottom)
                assertEquals(16,shutter.top-preview.bottom)
                assertTrue(preview.bottom<field<View>(a,"exposure").top && preview.bottom<field<View>(a,"controls").top)
            }
            presets.visibility=View.INVISIBLE
            field<View>(a,"lowerScrim").alpha=0f
            dial.visibility=View.VISIBLE; dial.drawZoom(10f,1f,10f,listOf(1f,2f,5f,10f),"10×")
            val screen=render(root,"${mode.lowercase()}-${ratio.lowercase()}-docked")
            val x=dial.left+dial.width/2; val band=dial.bottom-ZoomDial.STRIP_HEIGHT_DP
            val activeTextPixels=(x-25..x+25).sumOf { col -> (band+4..dial.bottom-4).count { row -> screen.getPixel(col,row)==GOLD } }
            assertTrue("10× is visible inside the strip",activeTextPixels>50)
            val colors=(band-2..band+2).map { screen.getPixel(x-100,it) }
            assertTrue("no bright divider across the strip",colors.zipWithNext().all { (a,b) -> abs(Color.red(a)-Color.red(b))<6 })
            assertNotEquals(screen.getPixel(x-100,dial.bottom-2),screen.getPixel(x-100,dial.bottom+2))
            field<View>(a,"lowerScrim").alpha=1f
        }
        controller.pause().stop().destroy()
    }
    @Test fun zoomDialMarksLabelEverySupportedWholeNumberButDoNotInventZoom() {
        assertEquals((1..10).map(Int::toFloat),wholeZoomMarks(1f,10f,listOf(1f,2f,5f,10f)))
        assertEquals(listOf(.5f,1f,2f,3f,4f,4.8f),wholeZoomMarks(.5f,4.8f,listOf(.5f,1f,2f,4.8f)))
        assertEquals((1..10).map(Int::toFloat)+listOf(20f,30f),wholeZoomMarks(1f,30f,listOf(1f,2f,5f,10f,20f,30f)))
    }

    @Test fun compactVideoGridKeepsEveryLabelAndTouchTargetInside() {
        val base=Robolectric.buildActivity(Activity::class.java).setup().get()
        for((theme,lang) in listOf(CamTheme.BLACK to "en",CamTheme.WHITE to "ar",CamTheme.GRAY to "fr",CamTheme.GLASS to "en")) {
            base.camPrefs().edit().putString("appearance",theme.name).putString("language",lang).commit()
            val controller=Robolectric.buildActivity(CameraActivity::class.java).create().start().resume().visible()
            val a=controller.get(); val root=field<View>(a,"root"); val sheet=field<ViewGroup>(a,"sheet")
            enumField(a,"currentMode","VIDEO")
            val open=a.javaClass.getDeclaredMethod("showControls",Boolean::class.javaPrimitiveType).apply { isAccessible=true }
            for((width,height) in listOf(400 to 866,340 to 720)) {
                open.invoke(a,false); render(root,"pre-grid-$lang-$width",width,height); arrange(a)
                open.invoke(a,true); render(root,"compact-grid-${theme.name.lowercase()}-$lang-$width",width,height)
                assertTrue(sheet.height < width)
                val edit=field<TextView>(a,"editShortcuts")
                assertTrue("$lang $width ${edit.text}",edit.layout.lineCount==1 && edit.layout.getLineEnd(0)==edit.text.length && edit.layout.getLineWidth(0)<=edit.width+1)
                for(i in 1 until sheet.childCount) {
                    val row=sheet.getChildAt(i) as ViewGroup
                    for(j in 0 until row.childCount) {
                        val cell=row.getChildAt(j) as ViewGroup
                        assertTrue(cell.width>=48 && cell.height>=48 && cell.left>=0 && cell.right<=row.width)
                        for(text in descendants(cell).filterIsInstance<TextView>()) {
                            if(text.text.isEmpty()) continue
                            assertTrue("$lang $width ${text.text}",text.top>=0 && text.bottom<=cell.height)
                            val layout=checkNotNull(text.layout)
                            assertTrue("$lang $width ${text.text}",layout.lineCount==1 && layout.height<=text.height && layout.getLineEnd(0)==text.text.length && layout.getLineWidth(0)<=text.width+1 && layout.getEllipsisCount(0)==0)
                        }
                    }
                }
            }
            controller.pause().stop().destroy()
        }
    }
    @Test fun settingsThemesLocalesAndIconPixels() {
        val base=Robolectric.buildActivity(Activity::class.java).setup().get()
        for((theme,lang) in listOf(CamTheme.BLACK to "en",CamTheme.WHITE to "ar",CamTheme.GRAY to "fr",CamTheme.GLASS to "en")) {
            base.camPrefs().edit().putString("appearance",theme.name).putString("language",lang).commit()
            val controller=Robolectric.buildActivity(CameraActivity::class.java).create().start().resume().visible()
            val a=controller.get(); val root=field<View>(a,"root")
            assertEquals(theme,a.camTheme)
            assertEquals(if(lang=="ar") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR,root.layoutDirection)
            val expected=when(lang) { "ar"->"فيديو"; "fr"->"VIDÉO"; else->"VIDEO" }
            assertTrue(descendants(root).filterIsInstance<TextView>().any { it.text.toString()==expected })
            a.showCameraSettings({},{}); shadowOf(Looper.getMainLooper()).idle()
            val dialog=ShadowDialog.getLatestDialog(); assertNotNull(dialog)
            val content=dialog.findViewById<View>(android.R.id.content); render(content,"settings-${theme.name.lowercase()}-$lang")
            val settings=when(lang) { "ar"->"الإعدادات"; "fr"->"Réglages"; else->"Settings" }
            assertTrue(descendants(content).filterIsInstance<TextView>().any { it.text.toString()==settings })
            val widget=descendants(content).filterIsInstance<android.widget.Switch>().first()
            val previous=a.camPrefs().getBoolean("zoomHaptics",true); widget.performClick()
            assertEquals(!previous,a.camPrefs().getBoolean("zoomHaptics",true))
            dialog.dismiss(); controller.pause().stop().destroy()
        }
        val icon=base.getDrawable(R.mipmap.icam_launcher)!!
        val bitmap=Bitmap.createBitmap(192,192,Bitmap.Config.ARGB_8888)
        icon.setBounds(8,8,184,184); icon.draw(Canvas(bitmap))
        File(dir,"launcher-adaptive.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        assertTrue(Color.alpha(bitmap.getPixel(96,96))>0)
    }
    @Test fun localizedAboutOpensFromSettings() {
        val base=Robolectric.buildActivity(Activity::class.java).setup().get()
        for((lang,about,developer) in listOf(Triple("en","About","Developer"),Triple("ar","حول التطبيق","المطوّر"),Triple("fr","À propos","Développeur"))) {
            base.camPrefs().edit().putString("language",lang).putString("appearance",if(lang=="fr") "WHITE" else if(lang=="ar") "GLASS" else "BLACK").commit()
            val controller=Robolectric.buildActivity(CameraActivity::class.java).create().start().resume().visible()
            val activity=controller.get(); activity.showCameraSettings({},{}); shadowOf(Looper.getMainLooper()).idle()
            val settings=ShadowDialog.getLatestDialog()
            val settingsContent=settings.findViewById<View>(android.R.id.content); render(settingsContent,"about-entry-$lang")
            val entry=descendants(settingsContent).filterIsInstance<TextView>().single { it.text.toString()==about }
            (entry.parent as View).performClick(); shadowOf(Looper.getMainLooper()).idle()
            val dialog=ShadowDialog.getLatestDialog(); assertNotSame(settings,dialog)
            val content=dialog.findViewById<View>(android.R.id.content); render(content,"about-$lang")
            val texts=descendants(content).filterIsInstance<TextView>()
            assertTrue(texts.any { it.text.toString()==developer })
            val name=texts.single { it.text.toString()=="SilentCobra" }
            assertEquals(View.TEXT_DIRECTION_LTR,name.textDirection)
            assertEquals(if(lang=="ar") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR,name.layoutDirection)
            assertTrue(texts.any { it.text.toString()==activity.cameraLocaleContext().getString(R.string.cam_about_description) })
            dialog.dismiss(); settings.dismiss(); controller.pause().stop().destroy()
        }
    }
    @Test fun privacyCopyAndPeaking() {
        val a=Robolectric.buildActivity(Activity::class.java).setup().get()
        val original=File(a.filesDir,"captures/fixture.jpg").apply { parentFile!!.mkdirs() }
        val img=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        original.outputStream().use { assertTrue(img.compress(Bitmap.CompressFormat.JPEG,90,it)) }
        ExifInterface(original).apply {
            setLatLong(36.25,6.62); setAttribute(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION,"fixture metadata"); saveAttributes()
        }
        val before=original.readBytes()
        val uri=androidx.core.content.FileProvider.getUriForFile(a,"${a.packageName}.media",original)
        val safe=PrivatePhotoShare.copy(a,uri)
        assertNotEquals(uri,safe)
        val sanitized=a.contentResolver.openInputStream(safe)!!.use { ExifInterface(it) }
        assertNull(sanitized.latLong); assertNull(sanitized.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
        assertEquals(90,sanitized.rotationDegrees)
        assertArrayEquals(before,original.readBytes())
        assertNotNull(ExifInterface(original).latLong)
        val uniform=IntArray(20*16){Color.GRAY}; assertTrue(FocusPeaking.edgePixels(uniform,20,16).all { it==0 })
        val edge=IntArray(20*16) { i -> if(i%20<10) Color.BLACK else Color.WHITE }
        val green=FocusPeaking.edgePixels(edge,20,16)
        assertTrue(green.count { it!=0 } in 20..40); assertTrue(green[8*20+9] and 0xFFFFFF==0x53FF88)
    }
    @Test fun nativeVersusFallbackAndExactGrid() {
        val hd=VideoChoice(Quality.HD,android.util.Size(1280,720),"HD",60)
        val fhd=VideoChoice(Quality.FHD,android.util.Size(1920,1080),"1080p",30)
        val caps=listOf(hd,fhd)
        assertEquals(hd,VideoRatePolicy.native60(caps,Quality.HD)); assertNull(VideoRatePolicy.native60(caps,Quality.FHD))
        assertEquals(fhd,VideoRatePolicy.fastest(caps,Quality.FHD))
        assertEquals(Quality.HD,VideoRatePolicy.qualityFor(mapOf(Quality.HD to hd.size),android.util.Size(720,1280)))
        assertEquals(1_000_000L,VideoSixtyExport.timeUs(60)); assertEquals(2_000_000L,VideoSixtyExport.timeUs(120))
        val grid=(0L..120L).map(VideoSixtyExport::timeUs)
        assertTrue(grid.zipWithNext().all { (a,b)->b-a in 16666..16667 })
    }
}
