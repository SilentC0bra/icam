package app.icam.camera

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.LocaleList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.util.Locale

internal fun Context.camPrefs() = getSharedPreferences("CameraActivity",Context.MODE_PRIVATE)
internal enum class CamTheme(val title:String, val background:Int, val text:Int, val muted:Int, val accent:Int, val plate:Int, val outline:Int) {
    BLACK("Black",0xFF101012.toInt(),app.icam.camera.WHITE,0xFFB9B9C1.toInt(),GOLD,0xFF26262B.toInt(),0xFF484850.toInt()),
    WHITE("White",0xFFF7F6F5.toInt(),0xFF15151C.toInt(),0xFF494951.toInt(),0xFF6E5000.toInt(),0xFFE9E8ED.toInt(),0xFFCDCCD5.toInt()),
    GRAY("Gray",0xFF38393F.toInt(),app.icam.camera.WHITE,0xFFD8D8DD.toInt(),GOLD,0xFF50515A.toInt(),0xFF6D6E79.toInt()),
    GLASS("Liquid Glass",0xFF101114.toInt(),app.icam.camera.WHITE,0xFFDDDEE2.toInt(),0xFFFFE28B.toInt(),0x9B2B2C31.toInt(),0x67EAF0F9.toInt());

    fun backdrop() = if(this==GLASS) GradientDrawable(GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xFF20232B.toInt(),background,0xFF16151A.toInt())) else android.graphics.drawable.ColorDrawable(background)
    fun surface(context:Context,radius:Int=24,highlight:Boolean=false):GradientDrawable {
        val g=if(this==GLASS) GradientDrawable(GradientDrawable.Orientation.TL_BR,
            when {
                highlight -> intArrayOf(0x93F4F6FC.toInt(),0x573D4551,0x68484B56)
                radius>=32 && radius<40 -> intArrayOf(0x9A858D98.toInt(),0xAB32343A.toInt(),0xDA111116.toInt())
                else -> intArrayOf(0x687D8492,0x443D424D,0x7D121419)
            }) else GradientDrawable().apply { setColor(if(highlight) blend(plate,accent,.16f) else plate) }
        g.cornerRadius=context.dp(radius).toFloat()
        g.setStroke(context.dp(1),if(this==GLASS && highlight) 0xAAF5F7FF.toInt() else outline)
        return g
    }
    private fun blend(a:Int,b:Int,t:Float)=Color.rgb((Color.red(a)*(1-t)+Color.red(b)*t).toInt(),
        (Color.green(a)*(1-t)+Color.green(b)*t).toInt(),(Color.blue(a)*(1-t)+Color.blue(b)*t).toInt())
}
internal val Context.camTheme get() = runCatching { CamTheme.valueOf(camPrefs().getString("appearance",null).orEmpty()) }.getOrDefault(CamTheme.BLACK)
internal val Context.camLanguage get() = camPrefs().getString("language","en")?.takeIf { it in listOf("ar","en","fr") } ?: "en"
internal val Context.camRtl get() = camLanguage=="ar"
internal fun Context.cameraLocaleContext():Context {
    val locale=Locale.forLanguageTag(camLanguage)
    return createConfigurationContext(Configuration(resources.configuration).apply { setLocales(LocaleList(locale)); setLayoutDirection(locale) })
}
internal fun Context.word(key:String,vararg args:Any):String {
    if(key.isEmpty()) return key
    val id=CameraStrings.ids[key]
    val raw=if(id==null || camLanguage=="en") key else resources.getString(id)
    return if(args.isEmpty()) raw else String.format(Locale.forLanguageTag(camLanguage),raw,*args)
}

@Suppress("UseSwitchCompatOrMaterialCode")
internal fun CameraActivity.showCameraSettings(changed:()->Unit, restart:()->Unit) {
    val palette=camTheme
    val prefs=camPrefs()
    val dialog=Dialog(this,if(palette==CamTheme.WHITE) android.R.style.Theme_Material_Light_NoActionBar else android.R.style.Theme_Material_NoActionBar)
    val settings=LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL
        layoutDirection=if(camRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setPadding(dp(20),dp(18),dp(20),dp(16))
    }
    fun title(text:String,size:Float)=label(text,size,palette.text).apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL; setPadding(dp(12),0,dp(12),0) }
    val toolbar=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
    toolbar.addView(title("Settings",27f), LinearLayout.LayoutParams(0,dp(54),1f))
    toolbar.addView(label("Done",15f,palette.accent).apply { background=palette.surface(context,20); setOnClickListener { dialog.dismiss() } },LinearLayout.LayoutParams(dp(84),dp(42)))
    settings.addView(toolbar)
    val scroll=ScrollView(this).apply { isFillViewport=false }
    val items=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(0,dp(9),0,dp(20)) }
    settings.addView(scroll,LinearLayout.LayoutParams(-1,0,1f)); scroll.addView(items)
    fun heading(text:String) = items.addView(title(text,13f).apply { setTextColor(palette.muted); setTypeface(typeface,Typeface.BOLD) },LinearLayout.LayoutParams(-1,dp(45)))
    fun row(text:String,choice:String, click:()->Unit) {
        val line=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL; background=palette.surface(context,17); isClickable=true; isFocusable=true; setOnClickListener { click() } }
        line.addView(title(text,16f),LinearLayout.LayoutParams(0,dp(52),1f))
        line.addView(label(choice,14f,palette.accent).apply { setPadding(dp(10),0,dp(15),0); ellipsize=TextUtils.TruncateAt.END },LinearLayout.LayoutParams(-2,dp(52)))
        items.addView(line,LinearLayout.LayoutParams(-1,dp(52)).apply { bottomMargin=dp(8) })
    }
    fun toggle(text:String,key:String,init:Boolean) {
        val button=Switch(this).apply {
            this.text=word(text); setTextColor(palette.text); textSize=16f; isChecked=prefs.getBoolean(key,init)
            background=palette.surface(context,17); setPadding(dp(13),0,dp(13),0)
            setOnCheckedChangeListener { _, state -> prefs.edit().putBoolean(key,state).apply(); changed() }
        }
        items.addView(button,LinearLayout.LayoutParams(-1,dp(52)).apply { bottomMargin=dp(8) })
    }
    fun choose(text:String,all:Array<String>,active:Int,apply:(Int)->Unit) {
        android.app.AlertDialog.Builder(this).setTitle(word(text)).setSingleChoiceItems(all,active) { sub,i -> sub.dismiss(); apply(i) }
            .setNegativeButton(word("Cancel"),null).show()
    }
    val codes=listOf("ar","en","fr"); val languages=arrayOf("العربية","English","Français")
    heading("Appearance")
    row("Language",languages[codes.indexOf(camLanguage)]) { choose("Language",languages,codes.indexOf(camLanguage)) { i ->
        if(codes[i]!=camLanguage) { prefs.edit().putString("language",codes[i]).apply(); dialog.dismiss(); restart() }
    } }
    row("Theme",palette.title) { choose("Theme",CamTheme.entries.map{word(it.title)}.toTypedArray(),palette.ordinal) { i ->
        if(i!=palette.ordinal) { prefs.edit().putString("appearance",CamTheme.entries[i].name).apply(); dialog.dismiss(); restart() }
    } }
    heading("Camera controls")
    toggle("Zoom haptics","zoomHaptics",true); toggle("Grid","gridEnabled",false)
    toggle("Horizon level","horizonLevel",false); toggle("Remember camera mode and aspect","rememberCamera",false)
    heading("App information")
    row("About","icam") { showCameraAbout() }
    val safe=android.widget.FrameLayout(this).apply {
        background=palette.backdrop(); fitsSystemWindows=true
        addView(settings,android.widget.FrameLayout.LayoutParams(-1,-1))
    }
    dialog.setContentView(safe); dialog.show(); dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT)
}

internal fun CameraActivity.showCameraAbout() {
    val palette=camTheme
    val dialog=Dialog(this,if(palette==CamTheme.WHITE) android.R.style.Theme_Material_Light_NoActionBar else android.R.style.Theme_Material_NoActionBar)
    val container=android.widget.FrameLayout(this).apply { background=palette.backdrop(); fitsSystemWindows=true }
    val page=LinearLayout(this).apply {
        orientation=LinearLayout.VERTICAL
        layoutDirection=if(camRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        setPadding(dp(20),dp(18),dp(20),dp(16))
    }
    val toolbar=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
    toolbar.addView(label("About",27f,palette.text).apply { gravity=Gravity.START or Gravity.CENTER_VERTICAL; setPadding(dp(10),0,dp(10),0) },LinearLayout.LayoutParams(0,dp(54),1f))
    toolbar.addView(label("Done",15f,palette.accent).apply { background=palette.surface(context,20); setOnClickListener { dialog.dismiss() } },LinearLayout.LayoutParams(dp(84),dp(42)))
    page.addView(toolbar)
    val scroll=ScrollView(this)
    val card=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(20),dp(18),dp(20),dp(20)); background=palette.surface(context,21) }
    fun line(key:String,size:Float,color:Int,top:Int=0,bold:Boolean=false)=TextView(this).apply {
        text=if(key=="About description") cameraLocaleContext().getString(R.string.cam_about_description) else word(key); textSize=size; setTextColor(color); gravity=Gravity.START; textAlignment=View.TEXT_ALIGNMENT_VIEW_START
        textDirection=if(camRtl) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
        if(bold) setTypeface(typeface,Typeface.BOLD)
    }.also { card.addView(it,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(top) }) }
    line("icam",25f,palette.text,bold=true)
    line("About description",16f,palette.text,8)
    line("Developer",13f,palette.muted,19,true)
    line("SilentCobra",17f,palette.text,4,true).apply { textDirection=View.TEXT_DIRECTION_LTR }
    scroll.addView(card,android.widget.FrameLayout.LayoutParams(-1,-2)); page.addView(scroll,LinearLayout.LayoutParams(-1,0,1f).apply { topMargin=dp(14) })
    container.addView(page,android.widget.FrameLayout.LayoutParams(-1,-1)); dialog.setContentView(container)
    dialog.show(); dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT)
}
