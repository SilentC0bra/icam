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
}
