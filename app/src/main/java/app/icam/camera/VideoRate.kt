package app.icam.camera

import android.util.Size
import androidx.camera.video.Quality

internal enum class VideoRate { AVAILABLE, NATIVE_60, EXPORT_60 }
internal val qualityNames = linkedMapOf(Quality.UHD to "4K", Quality.FHD to "1080p", Quality.HD to "HD", Quality.SD to "SD")
internal object VideoRatePolicy {
    fun native60(choices:List<VideoChoice>, quality:Quality?) = choices.firstOrNull { it.quality==quality && it.fps==60 }
    fun fastest(choices:List<VideoChoice>, quality:Quality?) = choices.filter { it.quality==quality }.maxByOrNull { it.fps }
    fun qualityFor(qualities:Map<Quality,Size>, resolution:Size?):Quality? = resolution?.let { r ->
        qualities.entries.firstOrNull { (_,s) -> s==r || (s.width==r.height && s.height==r.width) }?.key
    }
}
