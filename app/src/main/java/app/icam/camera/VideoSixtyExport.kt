package app.icam.camera

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** SDR MP4: decode each real frame and repeat it on a constant 60 fps timeline, with supported MP4 audio passed through unchanged. */
internal object VideoSixtyExport {
    fun timeUs(index:Long):Long = index/60*1_000_000L + index%60*1_000_000L/60

    // Android's MPEG-4 writer supports both AMR sample entries as well as AAC.
    // CameraX can select AMR on older cameras. Do not transcode or drop its packets.
    internal fun supportedAudioMime(mime:String?):Boolean = when(mime) {
        MediaFormat.MIMETYPE_AUDIO_AAC, MediaFormat.MIMETYPE_AUDIO_AMR_NB, MediaFormat.MIMETYPE_AUDIO_AMR_WB -> true
        else -> false
    }

    internal const val MAX_UNDRAINED_VIDEO_FRAMES=8L
    internal fun roomForFrame(submitted:Long,written:Long)=submitted-written<MAX_UNDRAINED_VIDEO_FRAMES
    internal fun audioDue(audioTimeUs:Long,originUs:Long,videoTimeUs:Long)=audioTimeUs>=0 && audioTimeUs-originUs<=videoTimeUs

    fun transcode(input:File,output:File) {
        check(input!=output && input.length()>0 && output.length()==0L)
        check(output.parentFile?.usableSpace?.let { it >= input.length()+16*1024*1024 }==true) { "Not enough space for a separate 60 fps file" }
        val video=MediaExtractor(); val audio=MediaExtractor()
        var decoder:MediaCodec?=null; var encoder:MediaCodec?=null; var inputSurface:Surface?=null
        var render:FrameSurface?=null; var writerThread:Thread?=null
        var completed=false
        var outputWidth=0; var outputHeight=0; var expectedAudioMime:String?=null
        try {
            video.setDataSource(input.absolutePath); audio.setDataSource(input.absolutePath)
            val videoTrack=findTrack(video,"video/"); val audioTrack=findTrack(audio,"audio/")
            check(videoTrack>=0) { "No input video" }
            video.selectTrack(videoTrack)
            val inputFormat=video.getTrackFormat(videoTrack)
            val mime=checkNotNull(inputFormat.getString(MediaFormat.KEY_MIME))
            val width=inputFormat.getInteger(MediaFormat.KEY_WIDTH)
            val height=inputFormat.getInteger(MediaFormat.KEY_HEIGHT)
            outputWidth=width; outputHeight=height
            check(width%2==0 && height%2==0) { "Unsupported frame dimensions" }
            val orientation=if(inputFormat.containsKey(MediaFormat.KEY_ROTATION)) inputFormat.getInteger(MediaFormat.KEY_ROTATION) else 0
            inputFormat.setInteger(MediaFormat.KEY_ROTATION,0)
            check(video.sampleTime>=0) { "Empty video track" }
            if(audioTrack>=0) audio.selectTrack(audioTrack)
            val audioFormat=if(audioTrack>=0) audio.getTrackFormat(audioTrack) else null
            if(audioFormat!=null) {
                expectedAudioMime=audioFormat.getString(MediaFormat.KEY_MIME)
                check(supportedAudioMime(expectedAudioMime)) { "Cannot preserve this audio track" }
            }
            val originUs=min(video.sampleTime,audio.sampleTime.takeIf { it>=0 } ?: Long.MAX_VALUE)
            val rawDuration=if(inputFormat.containsKey(MediaFormat.KEY_DURATION)) inputFormat.getLong(MediaFormat.KEY_DURATION) else -1L
            val target=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_FRAME_RATE,60)
                setInteger(MediaFormat.KEY_BIT_RATE,(width.toLong()*height*10L).coerceIn(1_000_000L,55_000_000L).toInt())
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
                if(android.os.Build.VERSION.SDK_INT>=29) setInteger(MediaFormat.KEY_MAX_B_FRAMES,0)
            }
            val e=configureEncoder(target,width,height).also { encoder=it }
            val encSurface=e.createInputSurface().also { inputSurface=it }
            e.start()
            val screen=FrameSurface(encSurface,width,height).also { render=it }
            val d=MediaCodec.createDecoderByType(mime).also { decoder=it }
            d.configure(inputFormat,screen.decoderSurface,null,0); d.start()
            val written=AtomicLong()
            // The surface producer and codec output must progress independently. In particular a gap
            // in the source can require many back-to-back repeats while a slow codec still owns buffers.
            val writer=FutureTask<Long> {
                val m=MediaMuxer(output.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                var started=false
                try {
                    if(orientation in listOf(90,180,270)) m.setOrientationHint(orientation)
                    var newVideo=-1; var newAudio=-1
                    val out=MediaCodec.BufferInfo(); val sound=MediaCodec.BufferInfo()
                    val audioBytes=audioFormat?.let { ByteBuffer.allocateDirect(256*1024) }
                    fun audioThrough(videoPts:Long) {
                        if(newAudio<0 || audioBytes==null) return
                        while(audioDue(audio.sampleTime,originUs,videoPts)) {
                            check(!Thread.currentThread().isInterrupted) { "Audio copy interrupted" }
                            audioBytes.clear()
                            val size=audio.readSampleData(audioBytes,0); check(size in 1..audioBytes.capacity())
                            val flags=if(audio.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC!=0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                            sound.set(0,size,audio.sampleTime-originUs,flags)
                            m.writeSampleData(newAudio,audioBytes,sound); audio.advance()
                        }
                    }
                    var end=false
                    while(!end) {
                        check(!Thread.currentThread().isInterrupted) { "Video encoder drain interrupted" }
                        val index=e.dequeueOutputBuffer(out,20_000L)
                        when {
                            index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                check(!started)
                                newVideo=m.addTrack(e.outputFormat)
                                newAudio=audioFormat?.let(m::addTrack) ?: -1
                                m.start(); started=true
                            }
                            index>=0 -> {
                                try {
                                    if(out.size>0 && out.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                                        // Keep both MP4 tracks fed in time order, not all audio at the end.
                                        audioThrough(out.presentationTimeUs)
                                        val b=checkNotNull(e.getOutputBuffer(index)); b.position(out.offset); b.limit(out.offset+out.size)
                                        m.writeSampleData(newVideo,b,out); written.incrementAndGet()
                                    }
                                    end=out.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                                } finally { e.releaseOutputBuffer(index,false) }
                            }
                        }
                    }
                    check(started && written.get()>0) { "No encoded video frames" }
                    audioThrough(Long.MAX_VALUE)
                    m.stop(); started=false
                    written.get()
                } finally {
                    if(started) runCatching { m.stop() }
                    m.release()
                }
            }
            writerThread=Thread(writer,"icam-60fps-drain").apply { isDaemon=true; start() }
            val decoded=MediaCodec.BufferInfo()
            var inputEnd=false; var decodeEnd=false; var inputOrigin=-1L; var previousPts=-1L; var lastFrameDelta=33_333L
            var frame=0L; var lastProgress=System.nanoTime()
            fun repeatUntil(endUs:Long) {
                while(timeUs(frame)<endUs) {
                    check(!Thread.currentThread().isInterrupted) { "Export interrupted" }
                    val deadline=System.nanoTime()+15_000_000_000L
                    while(!roomForFrame(frame,written.get())) {
                        if(writer.isDone) writer.get()
                        check(System.nanoTime()<deadline) { "Video encoder did not free a buffer" }
                        Thread.sleep(3)
                    }
                    if(writer.isDone) writer.get()
                    screen.render((inputOrigin-originUs+timeUs(frame))*1000L)
                    frame++
                }
            }
            while(!decodeEnd) {
                if(writer.isDone) writer.get()
                var progressed=false
                if(!inputEnd) {
                    val index=d.dequeueInputBuffer(0)
                    if(index>=0) {
                        val buffer=checkNotNull(d.getInputBuffer(index)); buffer.clear()
                        val n=video.readSampleData(buffer,0)
                        if(n<0) { d.queueInputBuffer(index,0,0,0L,MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEnd=true }
                        else { d.queueInputBuffer(index,0,n,video.sampleTime,0); video.advance() }
                        progressed=true
                    }
                }
                val index=d.dequeueOutputBuffer(decoded,12_000L)
                if(index>=0) {
                    val pts=decoded.presentationTimeUs; val isFrame=decoded.size>0
                    decodeEnd=decoded.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    if(isFrame && (previousPts<0 || pts>previousPts)) {
                        if(inputOrigin<0) inputOrigin=pts
                        if(previousPts>=0) {
                            check(pts-previousPts<=30_000_000) { "Unexpected video timestamps" }
                            lastFrameDelta=(pts-previousPts).coerceIn(16_667,250_000)
                            // Camera timestamps drift a little. Accept the nearest frame within 1 ms of the grid.
                            repeatUntil(max(0L,pts-inputOrigin-1_000L))
                        }
                        d.releaseOutputBuffer(index,true); screen.receive(); previousPts=pts
                    } else d.releaseOutputBuffer(index,false)
                    progressed=true
                }
                if(progressed) lastProgress=System.nanoTime() else check(System.nanoTime()-lastProgress<15_000_000_000L) { "Video decoder stopped responding" }
            }
            check(inputOrigin>=0 && previousPts>=inputOrigin) { "No decoded video frames" }
            val last=previousPts-inputOrigin
            val duration=rawDuration.takeIf { it>last && it-last<=500_000L } ?: (last+lastFrameDelta)
            repeatUntil(duration)
            e.signalEndOfInputStream()
            val encoded=writer.get(20,TimeUnit.SECONDS)
            check(encoded==frame && frame>0) { "The encoder dropped frames" }
            completed=true
        } finally {
            writerThread?.interrupt()
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }
            runCatching { render?.close() }; runCatching { inputSurface?.release() }
            runCatching { encoder?.stop() }; runCatching { encoder?.release() }
            runCatching { writerThread?.join(1500) }
            runCatching { video.release() }
            if(writerThread?.isAlive!=true) runCatching { audio.release() }
            if(!completed) output.delete()
        }
        try { verify(output,outputWidth,outputHeight,expectedAudioMime) }
        catch(e:Exception) { output.delete(); throw e }
    }

    // Offline encoding can run slower than real time. On some devices the codec does not
    // advertise 60 fps throughput even though it accepts a stream timed at 60 fps.
    private fun configureEncoder(target:MediaFormat,width:Int,height:Int):MediaCodec {
        val codecs=MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val fast=runCatching { codecs.findEncoderForFormat(target) }.getOrNull()
        val matching=codecs.codecInfos.filter { info -> info.isEncoder && runCatching {
            val c=info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
            (c.videoCapabilities?.isSizeSupported(width,height)==true) && MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in c.colorFormats
        }.getOrDefault(false) }.map { it.name }
        val candidates=(listOfNotNull(fast)+matching).distinct().take(4)
        var last:Exception?=null
        for(rate in listOf(60,30)) for(name in candidates) {
            target.setInteger(MediaFormat.KEY_FRAME_RATE,rate)
            var trial:MediaCodec?=null
            try {
                val codec=MediaCodec.createByCodecName(name).also { trial=it }
                codec.configure(target,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
                return codec
            } catch(e:Exception) { last=e; runCatching { trial?.release() } }
        }
        throw IllegalStateException("No encoder can export at this size",last)
    }

    private fun findTrack(extractor:MediaExtractor,prefix:String):Int = (0 until extractor.trackCount)
        .firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix)==true } ?: -1

    private fun verify(output:File,width:Int,height:Int,expectedAudioMime:String?) {
        val check=MediaExtractor()
        try {
            check.setDataSource(output.absolutePath)
            val track=findTrack(check,"video/"); val sound=findTrack(check,"audio/")
            check(track>=0 && (sound>=0)==(expectedAudioMime!=null))
            if(sound>=0) check(check.getTrackFormat(sound).getString(MediaFormat.KEY_MIME)==expectedAudioMime)
            val format=check.getTrackFormat(track)
            check(format.getInteger(MediaFormat.KEY_WIDTH)==width && format.getInteger(MediaFormat.KEY_HEIGHT)==height)
            check.selectTrack(track); val first=check.sampleTime; var i=0L
            while(check.sampleTime>=0) {
                check(abs(check.sampleTime-first-timeUs(i))<=100) { "Export is not constant 60 fps" }
                i++; check.advance()
            }
            check(i>0)
        } finally { check.release() }
    }
}

/** One GL context, a decoder texture and an encoder window, all owned by the export worker. */
private class FrameSurface(encoder:Surface, private val width:Int, private val height:Int):Closeable {
    private val display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var glContext=EGL14.EGL_NO_CONTEXT
    private var window=EGL14.EGL_NO_SURFACE
    private val thread=HandlerThread("icam-export-frames")
    private val signal=Semaphore(0)
    private var texture:SurfaceTexture?=null
    private var surface:Surface?=null
    val decoderSurface get()=checkNotNull(surface)
    private var program=0
    private var textureId=0
    private val transform=FloatArray(16)
    private val points=ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f,-1f,0f,0f, 1f,-1f,1f,0f, -1f,1f,0f,1f, 1f,1f,1f,1f)); flip()
    }
    init {
        try {
            check(display!=EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display,IntArray(2),0,IntArray(2),0))
            val config=arrayOfNulls<android.opengl.EGLConfig>(1); val count=IntArray(1)
            val attrs=intArrayOf(EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,0x3142,1,EGL14.EGL_NONE)
            check(EGL14.eglChooseConfig(display,attrs,0,config,0,1,count,0) && count[0]>0)
            glContext=EGL14.eglCreateContext(display,config[0],EGL14.EGL_NO_CONTEXT,intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
            window=EGL14.eglCreateWindowSurface(display,config[0],encoder,intArrayOf(EGL14.EGL_NONE),0)
            check(glContext!=EGL14.EGL_NO_CONTEXT && window!=EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display,window,window,glContext))
            val vertex=compile(GLES20.GL_VERTEX_SHADER,"attribute vec2 pos; attribute vec2 uv; uniform mat4 transform; varying vec2 tex; void main(){ gl_Position=vec4(pos,0.0,1.0); tex=(transform*vec4(uv,0.0,1.0)).xy; }")
            val fragment=compile(GLES20.GL_FRAGMENT_SHADER,"#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 tex; uniform samplerExternalOES src; void main(){ gl_FragColor=texture2D(src,tex); }")
            program=GLES20.glCreateProgram(); GLES20.glAttachShader(program,vertex); GLES20.glAttachShader(program,fragment); GLES20.glLinkProgram(program)
            val status=IntArray(1); GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,status,0)
            GLES20.glDeleteShader(vertex); GLES20.glDeleteShader(fragment); check(status[0]!=0)
            val tex=IntArray(1); GLES20.glGenTextures(1,tex,0); textureId=tex[0]
            val oes=GLES11Ext.GL_TEXTURE_EXTERNAL_OES; GLES20.glBindTexture(oes,textureId)
            GLES20.glTexParameteri(oes,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR); GLES20.glTexParameteri(oes,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
            GLES20.glTexParameteri(oes,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE); GLES20.glTexParameteri(oes,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
            thread.start()
            texture=SurfaceTexture(textureId).apply { setDefaultBufferSize(width,height); setOnFrameAvailableListener({ signal.release() },Handler(thread.looper)) }
            surface=Surface(texture)
        } catch(e:Exception) { close(); throw e }
    }
    private fun compile(kind:Int,source:String):Int {
        val shader=GLES20.glCreateShader(kind); GLES20.glShaderSource(shader,source); GLES20.glCompileShader(shader)
        val result=IntArray(1); GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,result,0)
        check(result[0]!=0) { GLES20.glGetShaderInfoLog(shader) }; return shader
    }
    fun receive() {
        check(signal.tryAcquire(4,TimeUnit.SECONDS)) { "Decoder did not deliver a frame" }
        checkNotNull(texture).apply { updateTexImage(); getTransformMatrix(transform) }
    }
    fun render(ptsNs:Long) {
        GLES20.glViewport(0,0,width,height); GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,textureId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program,"src"),0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program,"transform"),1,false,transform,0)
        val pos=GLES20.glGetAttribLocation(program,"pos"); val uv=GLES20.glGetAttribLocation(program,"uv")
        GLES20.glEnableVertexAttribArray(pos); GLES20.glEnableVertexAttribArray(uv)
        points.position(0); GLES20.glVertexAttribPointer(pos,2,GLES20.GL_FLOAT,false,16,points)
        points.position(2); GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,16,points)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
        check(GLES20.glGetError()==GLES20.GL_NO_ERROR && EGLExt.eglPresentationTimeANDROID(display,window,ptsNs) && EGL14.eglSwapBuffers(display,window)) { "Couldn't encode the repeated frame" }
    }
    override fun close() {
        surface?.release(); texture?.release(); if(thread.isAlive) thread.quitSafely()
        if(display!=EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
            if(window!=EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display,window)
            if(glContext!=EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display,glContext)
            EGL14.eglTerminate(display); EGL14.eglReleaseThread()
        }
    }
}
