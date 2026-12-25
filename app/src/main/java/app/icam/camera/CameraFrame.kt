package app.icam.camera

import kotlin.math.min
import kotlin.math.roundToInt

internal data class CameraFrame(val top:Int,val width:Int,val height:Int) {
    companion object {
        fun fit(maxWidth:Int,top:Int,bottom:Int,aspect:Float):CameraFrame {
            val w=maxWidth.coerceAtLeast(1)
            val h=(bottom-top).coerceAtLeast(1)
            val width=min(w,(h*aspect).roundToInt()).coerceAtLeast(1)
            val height=min(h,(width/aspect).roundToInt()).coerceAtLeast(1)
            return CameraFrame(top+(h-height)/2,width,height)
        }
    }
}
