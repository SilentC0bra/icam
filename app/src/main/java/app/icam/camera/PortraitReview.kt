package app.icam.camera

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

internal class PortraitReview(context:Context,initial:Int,onChange:(Int)->Unit,onSave:()->Unit,onRetake:()->Unit):FrameLayout(context) {
    private val palette=context.camTheme
    private val amber=palette.accent
    private val muted=palette.muted
    private val panel=palette.plate
    private val image=ImageView(context).apply {
        scaleType=ImageView.ScaleType.FIT_CENTER
        contentDescription=context.word("Captured portrait preview")
    }
    private val value=text("",15f,amber,true)
    private val status=text("Finding the person in the photo…",13f,muted).apply {
        accessibilityLiveRegion=ACCESSIBILITY_LIVE_REGION_POLITE
        minHeight=dp(34)
    }
    private val scrubber=SeekBar(context).apply {
        max=100; progress=initial; isEnabled=false
        progressTintList=ColorStateList.valueOf(amber)
        progressBackgroundTintList=ColorStateList.valueOf(0xFF484850.toInt())
        thumbTintList=ColorStateList.valueOf(amber)
        contentDescription=context.word("Background blur strength")
        if(android.os.Build.VERSION.SDK_INT>=29) minWidth=dp(180)
        setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar:SeekBar,progress:Int,fromUser:Boolean) {
                setValue(progress)
                if(fromUser) onChange(progress)
            }
            override fun onStartTrackingTouch(seekBar:SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar:SeekBar) = Unit
        })
    }
    private val save=button("Save photo",true,onSave)
    private val retake=button("Retake",false,onRetake)
    private val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
    init {
        background=palette.backdrop(); isClickable=true; isFocusable=true
        addView(body,LayoutParams(-1,-1))
        body.addView(LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(20),dp(12),dp(20),dp(10))
            addView(text("Portrait",24f,palette.text,true))
            addView(text("Review before saving",13f,muted))
        },LinearLayout.LayoutParams(-1,-2))
        body.addView(image,LinearLayout.LayoutParams(-1,0,1f).apply { marginStart=dp(8); marginEnd=dp(8) })
        body.addView(LinearLayout(context).apply {
            setBackgroundColor(panel); orientation=LinearLayout.VERTICAL
            setPadding(dp(20),dp(13),dp(20),dp(12))
            addView(LinearLayout(context).apply {
                gravity=Gravity.CENTER_VERTICAL
                addView(text("Background blur",16f,palette.text,true),LinearLayout.LayoutParams(0,-2,1f))
                addView(value,LinearLayout.LayoutParams(-2,-2))
            })
            addView(scrubber,LinearLayout.LayoutParams(-1,dp(46)))
            addView(LinearLayout(context).apply {
                addView(text("Off",12f,muted),LinearLayout.LayoutParams(0,-2,1f))
                addView(text("Strong",12f,muted),LinearLayout.LayoutParams(-2,-2))
            })
            addView(status,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) })
            addView(LinearLayout(context).apply {
                addView(retake,LinearLayout.LayoutParams(0,dp(48),1f).apply { marginEnd=dp(8) })
                addView(save,LinearLayout.LayoutParams(0,dp(48),1.25f))
            })
        },LinearLayout.LayoutParams(-1,-2))
        setValue(initial); useControls(false,false)
    }
    fun setSafePadding(top:Int,bottom:Int) { setPadding(0,top,0,bottom) }
    fun showBitmap(bitmap:Bitmap) { image.setImageBitmap(bitmap) }
    fun showStyle(style:PhotoStyle) { image.colorFilter=style.filter() }
    fun update(statusText:String,canAdjust:Boolean,canSave:Boolean) {
        status.text=context.word(statusText); useControls(canAdjust,canSave)
    }
    fun select(strength:Int) { scrubber.progress=strength; setValue(strength) }
    fun working() { update("Saving full-resolution photo…",false,false); retake.isEnabled=false }
    private fun useControls(adjust:Boolean,saving:Boolean) {
        retake.isEnabled=true
        scrubber.isEnabled=adjust; scrubber.alpha=if(adjust) 1f else .42f
        save.isEnabled=saving; save.alpha=if(saving) 1f else .4f
    }
    private fun setValue(strength:Int) {
        value.text=if(strength==0) context.word("Off") else "$strength%"
        if(android.os.Build.VERSION.SDK_INT>=30) scrubber.stateDescription=if(strength==0) context.word("Off") else context.word("%d percent",strength)
    }
    private fun text(title:String,size:Float,color:Int,bold:Boolean=false)=TextView(context).apply {
        text=context.word(title); textSize=size; setTextColor(color)
        if(bold) setTypeface(Typeface.DEFAULT,Typeface.BOLD)
    }
    private fun button(title:String,primary:Boolean,click:()->Unit)=text(title,15f,if(primary) (if(palette==CamTheme.WHITE) app.icam.camera.WHITE else 0xFF171512.toInt()) else palette.text,true).apply {
        gravity=Gravity.CENTER
        background=GradientDrawable().apply {
            setColor(if(primary) amber else palette.plate); cornerRadius=dp(14).toFloat()
        }
        setOnClickListener { click() }
        isFocusable=true
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).roundToInt()
}
