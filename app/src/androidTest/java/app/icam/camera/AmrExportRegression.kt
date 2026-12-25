package app.icam.camera

import android.app.Activity
import android.app.Instrumentation
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.abs

/** Run on Android, using the synthetic-camera file captured on API 29. */
class AmrExportRegression: Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result=Bundle()
        val dir=File(targetContext.cacheDir,"amr-regression").apply { mkdirs() }
        try {
            val resultText=listOf(
                testFixture(dir,"api29-amr-original.mp4","f3fd4d0ce2f1d7f0701f459433cafed915ed920d29c8288667a5eb9bc3509fe9",360,false),
                testFixture(dir,"api29-stall-original.mp4","9ae3eeb033fc1ff4e477ece99b058918298b144d453873b5e82024d51119b2e4",437,true)
            ).joinToString("\n")
            result.putString("stream","\n$resultText\n")
            finish(Activity.RESULT_OK,result)
        } catch(t:Throwable) {
            Log.e("icam-regression","AMR export regression failed",t)
            result.putString("stream","\nICAM_AMR_REGRESSION_FAIL ${Log.getStackTraceString(t)}\n")
            finish(Activity.RESULT_CANCELED,result)
        } finally { dir.deleteRecursively() }
    }
    private fun testFixture(dir:File,name:String,fingerprint:String,packetCount:Int,hasLongGap:Boolean):String {
        val original=File(dir,"original.mp4")
        val copy=File(dir,"copy.mp4").apply { delete() }
        context.assets.open(name).use { input -> original.outputStream().use { input.copyTo(it) } }
        val before=sha(original.readBytes()); check(before==fingerprint)
        val sourceSound=track(original,"audio/"); val sourcePicture=track(original,"video/")
        check(sourceSound.mime==MediaFormat.MIMETYPE_AUDIO_AMR_NB && sourceSound.times.size==packetCount)
        check(sourcePicture.width==720 && sourcePicture.height==404)
        if(hasLongGap) check(sourcePicture.times.size==142 && sourcePicture.times.zipWithNext().any { (a,b)->b-a>=350_000L })
        val task=java.util.concurrent.FutureTask { VideoSixtyExport.transcode(original,copy) }
        val worker=Thread(task,"icam-regression-capture").apply { isDaemon=true; start() }
        try { task.get(65,java.util.concurrent.TimeUnit.SECONDS) } finally { if(!task.isDone) worker.interrupt() }
        check(copy.isFile && copy.length()>0 && sha(original.readBytes())==before)
        val resultSound=track(copy,"audio/"); val resultPicture=track(copy,"video/")
        check(resultSound.mime==sourceSound.mime && resultSound.packets==sourceSound.packets) { "Audio packets changed" }
        check(resultSound.times.map { it-resultSound.times.first() }==sourceSound.times.map { it-sourceSound.times.first() }) { "Audio timing changed" }
        check(abs((resultPicture.times.first()-resultSound.times.first())-(sourcePicture.times.first()-sourceSound.times.first()))<=250) { "A/V offset changed" }
        check(resultPicture.width==sourcePicture.width && resultPicture.height==sourcePicture.height)
        check(resultPicture.times.size>sourcePicture.times.size)
        check(resultPicture.times.withIndex().all { (index,pts)-> abs(pts-resultPicture.times.first()-VideoSixtyExport.timeUs(index.toLong()))<=100 })
        return "ICAM_AMR_REGRESSION_PASS $name ${resultSound.packets.size} unchanged packets, ${resultPicture.times.size} frames at 60 fps, source unchanged"
    }
    private data class Track(val mime:String,val width:Int,val height:Int,val times:List<Long>,val packets:List<String>)
    private fun track(file:File,prefix:String):Track {
        val media=MediaExtractor()
        try {
            media.setDataSource(file.absolutePath)
            val index=(0 until media.trackCount).first { media.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix)==true }
            media.selectTrack(index)
            val format=media.getTrackFormat(index)
            val video=prefix=="video/"
            val times=ArrayList<Long>(); val packets=ArrayList<String>(); val buffer=ByteBuffer.allocate(4096)
            while(media.sampleTime>=0) {
                times.add(media.sampleTime)
                if(!video) {
                    buffer.clear()
                    val n=media.readSampleData(buffer,0); check(n in 1..buffer.capacity())
                    packets.add(sha(buffer.array().copyOf(n)))
                }
                media.advance()
            }
            return Track(checkNotNull(format.getString(MediaFormat.KEY_MIME)),if(video)format.getInteger(MediaFormat.KEY_WIDTH) else 0,
                if(video)format.getInteger(MediaFormat.KEY_HEIGHT) else 0,times,packets)
        } finally { media.release() }
    }
    private fun sha(data:ByteArray)=MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
