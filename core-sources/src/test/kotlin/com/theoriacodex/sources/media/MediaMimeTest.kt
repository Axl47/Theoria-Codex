package com.theoriacodex.sources.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaMimeTest {
    @Test
    fun `mime from file extension supports images and videos`() {
        assertEquals("image/jpeg", mimeFromFileExt("jpg"))
        assertEquals("video/mp4", mimeFromFileExt("mp4"))
        assertEquals("video/webm", mimeFromFileExt(".webm"))
        assertEquals("application/x-mpegURL", mimeFromFileExt("m3u8"))
        assertEquals("application/dash+xml", mimeFromFileExt(".mpd"))
        assertNull(mimeFromFileExt("unknown"))
    }

    @Test
    fun `infer mime from url supports query and fragment`() {
        assertEquals("video/mp4", inferMimeFromUrl("https://example.test/file.MP4?x=1#t=2"))
        assertEquals("video/mp4", inferMimeFromUrl("https://example.test/file.mp4/"))
        assertEquals("application/x-mpegURL", inferMimeFromUrl("https://example.test/hls/master.m3u8?token=1"))
        assertEquals("application/x-mpegURL", inferMimeFromUrl("https://example.test/hls/live%2Em3u8?token=1"))
        assertEquals("application/dash+xml", inferMimeFromUrl("https://example.test/dash/manifest.mpd/"))
        assertEquals("application/dash+xml", inferMimeFromUrl("https://example.test/dash/manifest%2Empd"))
        assertEquals("image/webp", inferMimeFromUrl("https://example.test/file.webp?token=abc"))
        assertNull(inferMimeFromUrl("https://example.test/file"))
        assertNull(inferMimeFromUrl("https://example.mp4"))
    }
}
