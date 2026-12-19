package app.icam.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

internal object DocumentScan {
    const val PAGE_LIMIT=12
    const val EDGE_LIMIT=2200

    fun load(source:File):Bitmap {
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(source.path,bounds)
        require(bounds.outWidth>0&&bounds.outHeight>0)
        var sample=1
        while(max(bounds.outWidth,bounds.outHeight)/sample>EDGE_LIMIT*1.5f) sample*=2
        val original=BitmapFactory.decodeFile(source.path,BitmapFactory.Options().apply { inSampleSize=sample })
            ?: throw IOException("Couldn't open document photo")
        val exif=ExifInterface(source)
        if(exif.rotationDegrees==0&&!exif.isFlipped) return original
        return try {
            Bitmap.createBitmap(original,0,0,original.width,original.height,Matrix().apply {
                if(exif.isFlipped) setScale(-1f,1f)
                if(exif.rotationDegrees!=0) postRotate(exif.rotationDegrees.toFloat())
            },true).also { if(it!==original) original.recycle() }
        } catch (t:Throwable) { original.recycle(); throw t }
    }

    fun initialCorners()=floatArrayOf(.07f,.07f,.93f,.07f,.93f,.93f,.07f,.93f)
    fun valid(p:FloatArray):Boolean {
        if(p.size!=8||p.any { !it.isFinite() || it !in 0f..1f }) return false
        for(i in 0..3) {
            val a=i*2; val b=(i+1)%4*2; val c=(i+2)%4*2
            val ax=p[b]-p[a]; val ay=p[b+1]-p[a+1]
            val bx=p[c]-p[b]; val by=p[c+1]-p[b+1]
            if(ax*by-ay*bx<=.007f || hypot(ax,ay)<.08f) return false
        }
        return true
    }
    fun straighten(input:Bitmap,corners:FloatArray,output:File) {
        require(valid(corners))
        val src=FloatArray(8) { i -> corners[i]*if(i%2==0) input.width else input.height }
        fun edge(a:Int,b:Int)=hypot(src[a*2]-src[b*2],src[a*2+1]-src[b*2+1])
        val wide=(edge(0,1)+edge(2,3))/2f
        val tall=(edge(1,2)+edge(3,0))/2f
        val scale=(EDGE_LIMIT/max(wide,tall)).coerceAtMost(1f)
        val w=(wide*scale).roundToInt().coerceAtLeast(2)
        val h=(tall*scale).roundToInt().coerceAtLeast(2)
        val transform=Matrix()
        check(transform.setPolyToPoly(src,0,floatArrayOf(0f,0f,w.toFloat(),0f,w.toFloat(),h.toFloat(),0f,h.toFloat()),0,4))
        val corrected=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try {
            Canvas(corrected).apply {
                drawColor(Color.WHITE)
                drawBitmap(input,transform,Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            }
            output.outputStream().use { if(!corrected.compress(Bitmap.CompressFormat.JPEG,94,it)) throw IOException("Couldn't encode page") }
        } finally { corrected.recycle() }
    }
    fun export(pages:List<File>,output:File) {
        require(pages.isNotEmpty()&&pages.size<=PAGE_LIMIT)
        val pdf=PdfDocument()
        try {
            pages.forEachIndexed { n,file ->
                val bmp=BitmapFactory.decodeFile(file.path) ?: throw IOException("Couldn't read page ${n+1}")
                // Size the sheet to the photo's corrected shape, with a standard letter-sized long edge.
                val ratio=792f/max(bmp.width,bmp.height)
                val w=(bmp.width*ratio).roundToInt().coerceAtLeast(1); val h=(bmp.height*ratio).roundToInt().coerceAtLeast(1)
                val page=pdf.startPage(PdfDocument.PageInfo.Builder(w,h,n+1).create())
                try { page.canvas.drawBitmap(bmp,null,RectF(0f,0f,w.toFloat(),h.toFloat()),Paint(Paint.FILTER_BITMAP_FLAG)) }
                finally { pdf.finishPage(page) }
            }
            output.outputStream().buffered().use { pdf.writeTo(it) }
        } finally { pdf.close() }
        if(output.length()<128) throw IOException("Couldn't write PDF")
    }
}
