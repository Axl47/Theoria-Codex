package com.theoriacodex.data.storage

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaFileTypesTest {
    @Test
    fun `stream and subtitle mime types map to their file extensions in any case`() {
        mapOf(
            "application/vnd.apple.mpegurl" to "m3u8",
            "Application/X-MpegURL; charset=utf-8" to "m3u8",
            "video/mp2t" to "ts",
            "video/iso.segment" to "m4s",
            "audio/aac" to "aac",
            "video/x-matroska" to "mkv",
            "text/vtt" to "vtt",
            "application/x-subrip" to "srt",
            "text/x-ssa" to "ass",
            "application/ttml+xml" to "ttml",
            "video/mp4" to "mp4",
        ).forEach { (mime, extension) -> assertEquals(mime, extension, mediaFileExtension(mime, null)) }
    }

    @Test
    fun `an unknown mime falls back to the url extension, then bin`() {
        assertEquals("vtt", mediaFileExtension("application/octet-stream", "https://x.test/s/en.vtt?sig=1#t"))
        assertEquals("m4s", mediaFileExtension(null, "https://x.test/seg/1.m4s"))
        assertEquals("bin", mediaFileExtension(null, "https://x.test/seg/1"))
    }
}
