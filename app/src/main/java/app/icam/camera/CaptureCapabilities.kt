package app.icam.camera

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraMetadata as M
import android.hardware.camera2.CaptureRequest as R
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.ExperimentalSessionConfig
import androidx.camera.core.ImageCapture
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture

internal data class VideoChoice(val quality: Quality, val size: Size, val name: String, val fps: Int) {
    val label get() = "$name · $fps fps"
    fun video(): VideoCapture<Recorder> {
        val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(quality)).build()
        return VideoCapture.Builder(recorder).setTargetFrameRate(Range(fps, fps)).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
    }
}

@OptIn(ExperimentalCamera2Interop::class)
@kotlin.OptIn(ExperimentalSessionConfig::class)
internal object CaptureCapabilities {
    fun id(info: CameraInfo): String? = runCatching { Camera2CameraInfo.from(info).cameraId }.getOrNull()

    fun videoQualities(info:CameraInfo):Map<Quality,Size> = runCatching {
        val list=Recorder.getVideoCapabilities(info).getSupportedQualities(androidx.camera.core.DynamicRange.SDR)
        qualityNames.keys.filter { it in list }.mapNotNull { q -> QualitySelector.getResolution(info,q)?.let { q to it } }.toMap()
    }.getOrDefault(emptyMap())

    fun video(info: CameraInfo, preview: () -> Preview): List<VideoChoice> = runCatching {
        val camera = Camera2CameraInfo.from(info)
        val streams = camera.getCameraCharacteristic(C.SCALER_STREAM_CONFIGURATION_MAP)
        val reportedRanges = info.supportedFrameRateRanges
        val qualities = Recorder.getVideoCapabilities(info).getSupportedQualities(androidx.camera.core.DynamicRange.SDR)
        val encoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
        buildList {
            for ((quality, label) in qualityNames) {
                if (quality !in qualities) continue
                val size = QualitySelector.getResolution(info, quality) ?: continue
                val duration = runCatching { streams?.getOutputMinFrameDuration(MediaRecorder::class.java, size) ?: 0L }.getOrDefault(0L)
                for (fps in listOf(24,25,30,48,50,60)) {
                    val range = Range(fps, fps)
                    if (range !in reportedRanges || duration > 1_000_000_000.0 / fps + 150_000) continue
                    if (fps == 60 && duration <= 0) continue // Do not assume a missing size-specific rate.
                    if (!encoders.any { codec ->
                        runCatching { codec.getCapabilitiesForType("video/avc").videoCapabilities
                            ?.areSizeAndRateSupported(size.width, size.height, fps.toDouble()) == true }.getOrDefault(false)
                    }) continue
                    val choice = VideoChoice(quality, size, label, fps)
                    if (range in info.getSupportedFrameRateRanges(SessionConfig(listOf(preview(), choice.video())))) add(choice)
                }
            }
        }
    }.getOrDefault(emptyList())

    fun panoramaFov(info: CameraInfo): Double? = runCatching {
        val c = Camera2CameraInfo.from(info)
        val sensor = c.getCameraCharacteristic(C.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val focal = c.getCameraCharacteristic(C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        (2 * kotlin.math.atan(maxOf(sensor.width, sensor.height) / (2.0 * focal))).takeIf { it in .45..1.75 }
    }.getOrNull()

    fun panorama(info: CameraInfo): Boolean = runCatching {
        val streams = Camera2CameraInfo.from(info).getCameraCharacteristic(C.SCALER_STREAM_CONFIGURATION_MAP)
        !streams?.getOutputSizes(SurfaceTexture::class.java).isNullOrEmpty() &&
            !streams?.getOutputSizes(ImageFormat.JPEG).isNullOrEmpty()
    }.getOrDefault(false)

    fun pro(info: CameraInfo): ProCaps = runCatching {
        val camera = Camera2CameraInfo.from(info)
        val features = (camera.getCameraCharacteristic(C.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf())
        val requestKeys = Camera2CameraInfo.extractCameraCharacteristics(info).availableCaptureRequestKeys.orEmpty()
        val exposure = M.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in features &&
            M.CONTROL_AE_MODE_OFF in (camera.getCameraCharacteristic(C.CONTROL_AE_AVAILABLE_MODES) ?: intArrayOf()) &&
            listOf(R.CONTROL_AE_MODE, R.SENSOR_SENSITIVITY, R.SENSOR_EXPOSURE_TIME).all { it in requestKeys }
        val iso = if (exposure) camera.getCameraCharacteristic(C.SENSOR_INFO_SENSITIVITY_RANGE) else null
        val time = if (exposure) camera.getCameraCharacteristic(C.SENSOR_INFO_EXPOSURE_TIME_RANGE) else null
        val focus = if (R.LENS_FOCUS_DISTANCE in requestKeys &&
            M.CONTROL_AF_MODE_OFF in (camera.getCameraCharacteristic(C.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()))
            camera.getCameraCharacteristic(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE)?.takeIf { it > 0f } else null
        val wb = if (R.CONTROL_AWB_MODE in requestKeys) (camera.getCameraCharacteristic(C.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf())
            .filter { it in whiteBalances.keys && it != M.CONTROL_AWB_MODE_AUTO } else emptyList()
        val raw = ImageCapture.OUTPUT_FORMAT_RAW_JPEG in ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
        ProCaps(iso?.takeIf { time != null }, time?.takeIf { iso != null }, focus, wb, raw,
            camera.getCameraCharacteristic(C.SENSOR_INFO_MAX_FRAME_DURATION))
    }.getOrDefault(ProCaps())

    val whiteBalances = linkedMapOf(
        M.CONTROL_AWB_MODE_AUTO to "Auto", M.CONTROL_AWB_MODE_DAYLIGHT to "Daylight",
        M.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "Cloudy", M.CONTROL_AWB_MODE_SHADE to "Shade",
        M.CONTROL_AWB_MODE_INCANDESCENT to "Tungsten", M.CONTROL_AWB_MODE_FLUORESCENT to "Fluorescent",
        M.CONTROL_AWB_MODE_WARM_FLUORESCENT to "Warm fluorescent", M.CONTROL_AWB_MODE_TWILIGHT to "Twilight"
    )
}

internal data class ProCaps(
    val iso: Range<Int>? = null, val time: Range<Long>? = null, val focusMax: Float? = null,
    val whiteBalance: List<Int> = emptyList(), val raw: Boolean = false, val frameDurationMax: Long? = null
) {
    val available get() = iso != null || focusMax != null || whiteBalance.isNotEmpty() || raw
}

@OptIn(ExperimentalCamera2Interop::class)
internal data class ProSettings(val iso: Int? = null, val shutterNs: Long? = null, val focus: Float? = null,
                                val whiteBalance: Int? = null) {
    fun requests(caps: ProCaps, autoIso: Int?, autoTime: Long?): CaptureRequestOptions {
        val options = CaptureRequestOptions.Builder()
        val isoRange = caps.iso
        val timeRange = caps.time
        if ((iso != null || shutterNs != null) && isoRange != null && timeRange != null) {
            val time = timeRange.clamp(shutterNs ?: autoTime ?: 16_666_667L)
            options.setCaptureRequestOption(R.CONTROL_AE_MODE, M.CONTROL_AE_MODE_OFF)
            options.setCaptureRequestOption(R.SENSOR_SENSITIVITY, isoRange.clamp(iso ?: autoIso ?: 100))
            options.setCaptureRequestOption(R.SENSOR_EXPOSURE_TIME, time)
            caps.frameDurationMax?.takeIf { it >= time }?.let {
                options.setCaptureRequestOption(R.SENSOR_FRAME_DURATION, maxOf(33_333_333L, time).coerceAtMost(it))
            }
        }
        focus?.let { distance -> caps.focusMax?.let {
            options.setCaptureRequestOption(R.CONTROL_AF_MODE, M.CONTROL_AF_MODE_OFF)
            options.setCaptureRequestOption(R.LENS_FOCUS_DISTANCE, distance.coerceIn(0f, it))
        } }
        whiteBalance?.takeIf { it in caps.whiteBalance }?.let { options.setCaptureRequestOption(R.CONTROL_AWB_MODE, it) }
        return options.build()
    }
}
