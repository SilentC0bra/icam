package app.icam.camera

import org.junit.Assert.*
import org.junit.Test

class VideoAudioPolicyTest {
    @Test fun mpeg4AudioPassthroughPolicy() {
        assertTrue(VideoSixtyExport.supportedAudioMime("audio/3gpp"))
        assertTrue(VideoSixtyExport.supportedAudioMime("audio/amr-wb"))
        assertTrue(VideoSixtyExport.supportedAudioMime("audio/mp4a-latm"))
        assertFalse(VideoSixtyExport.supportedAudioMime("audio/unsupported"))
        assertFalse(VideoSixtyExport.supportedAudioMime(null))
    }
    @Test fun longInputGapBoundsEncoderQueueAndInterleavesAudio() {
        var submitted=0L; var written=0L; var blocked=0
        repeat(22) {
            if(!VideoSixtyExport.roomForFrame(submitted,written)) {
                blocked++; written+=3
            }
            assertTrue(VideoSixtyExport.roomForFrame(submitted,written)); submitted++
            assertTrue(submitted-written<=VideoSixtyExport.MAX_UNDRAINED_VIDEO_FRAMES)
        }
        assertTrue(blocked>0)
        assertFalse(VideoSixtyExport.audioDue(-1L,10_000L,20_000L))
        assertTrue(VideoSixtyExport.audioDue(30_000L,10_000L,20_000L))
        assertFalse(VideoSixtyExport.audioDue(30_001L,10_000L,20_000L))
    }
}
