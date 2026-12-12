package com.theoriacodex.app.media

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.model.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoQualityPolicyTest {
    private val media = ImageRef("original", null, "video/mp4", videoVariants = listOf(
        VideoVariant("original", original = true), VideoVariant("1080", 1080),
        VideoVariant("720", 720), VideoVariant("480", 480), VideoVariant("360", 360),
    ))

    @Test fun `network defaults and explicit choices select renditions of one item (ADR 0074)`() {
        assertEquals("original", media.withVideoQuality(VideoQuality.AUTO, false).url)
        assertEquals("720", media.withVideoQuality(VideoQuality.AUTO, true).url)
        assertEquals("480", media.withVideoQuality(VideoQuality.DATA_SAVER, false).url)
        assertEquals("original", media.withVideoQuality(VideoQuality.BEST, true).url)
        assertEquals("1080", media.withVideoQuality(VideoQuality.AUTO, true, 1080).url)
        assertEquals(media.videoVariants, media.withVideoQuality(VideoQuality.DATA_SAVER, true).videoVariants)
    }

    @Test fun `feed cards use the smallest sensible stream only on metered networks (ADR 0074)`() {
        assertEquals("480", media.feedPreviewLocation(metered = true))
        assertEquals("original", media.feedPreviewLocation(metered = false))
        assertEquals("/saved.mp4", media.copy(localPath = "/saved.mp4").feedPreviewLocation(metered = true))
        assertEquals("original", media.copy(localPath = "   ").feedPreviewLocation(metered = false))
        val defaultStream = media.copy(url = "default")
        assertEquals("default", defaultStream.feedPreviewLocation(metered = false))
        val plain = ImageRef("plain", null, "video/mp4")
        assertEquals("plain", plain.feedPreviewLocation(metered = true))
        assertEquals(plain, plain.withVideoQuality(VideoQuality.DATA_SAVER, true))
    }

    @Test fun `selection carries rendition mime and animation exports obey network choices`() {
        val alternate = media.copy(videoVariants = listOf(VideoVariant("small.webm", 360, mime = "video/webm")))
        assertEquals("video/webm", alternate.withVideoQuality(VideoQuality.DATA_SAVER, true).mime)
        val settings = com.theoriacodex.data.repository.CacheSettings(downloadsOverMetered = false, downloadsOverRoaming = false)
        assertEquals(true, blockedAnimationExport(settings, true, false))
        assertEquals(true, blockedAnimationExport(settings, false, true))
        assertEquals(false, blockedAnimationExport(settings, false, false))
        assertEquals(false, blockedAnimationExport(settings.copy(downloadsOverMetered = true, downloadsOverRoaming = true), true, true))
    }

    @Test fun `offline media and unavailable resolution retain usable media (ADR 0074)`() {
        val local = media.copy(localPath = "/offline/video.mp4")
        assertEquals(local, local.withVideoQuality(VideoQuality.DATA_SAVER, true))
        assertEquals(media, media.withVideoQuality(VideoQuality.AUTO, true, 2160))
        assertEquals("1080", media.copy(videoVariants = listOf(VideoVariant("1080", 1080)))
            .withVideoQuality(VideoQuality.DATA_SAVER, true).url)
    }
}
