package com.theoriacodex.domain.model

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleTypesTest {
    @Test fun `an address names its subtitle format by extension, ignoring the query`() {
        assertEquals(VTT_MIME, subtitleMimeType("https://subs.test/en.vtt?token=a.srt"))
        assertEquals(SUBRIP_MIME, subtitleMimeType("https://subs.test/en.SRT"))
        assertEquals(SSA_MIME, subtitleMimeType("https://subs.test/en.ass"))
        assertEquals(SSA_MIME, subtitleMimeType("https://subs.test/en.ssa"))
        assertEquals(TTML_MIME, subtitleMimeType("https://subs.test/en.ttml"))
        assertNull(subtitleMimeType("https://subs.test/subtitle?id=4"))
    }

    @Test fun `a file's first bytes name its format, in UTF-8 or UTF-16`() {
        fun sniff(text: String, charset: Charset = Charsets.UTF_8) = sniffedSubtitleMimeType(text.toByteArray(charset))

        assertEquals(VTT_MIME, sniff("﻿WEBVTT\n\n00:00.000 --> 00:01.000\nHi"))
        assertEquals(SSA_MIME, sniff("\n[Script Info]\nScriptType: v4.00+"))
        assertEquals(TTML_MIME, sniff("<?xml version=\"1.0\"?><tt xmlns=\"http://www.w3.org/ns/ttml\"/>"))
        assertEquals(SUBRIP_MIME, sniff("1\r\n00:00:01,000 --> 00:00:02,000\r\nHi"))
        assertEquals(TTML_MIME, sniff("<tt xmlns=\"http://www.w3.org/ns/ttml\"/>"))
        assertEquals(VTT_MIME, sniff("WEBVTT\n", Charsets.UTF_16))
        assertEquals(SSA_MIME, sniff("﻿[Script Info]", Charsets.UTF_16LE))
        assertNull(sniff("<html><body>Not found</body></html>"))
    }

    @Test fun `a downloaded subtitle is kept by its content or address, but an empty body or a web page at a subtitle address is not (ADR 0252)`() {
        assertEquals(SUBRIP_MIME, downloadedSubtitleMimeType("1\n00:00:01,000 --> 00:00:02,000\nHi".toByteArray(Charsets.UTF_16), "https://subs.test/track"))
        assertEquals(SSA_MIME, downloadedSubtitleMimeType("Dialogue: 0,0:00:01.00".encodeToByteArray(), "https://subs.test/en.ass"))
        assertNull(downloadedSubtitleMimeType(ByteArray(0), "https://subs.test/en.vtt"))
        assertNull(downloadedSubtitleMimeType("<!DOCTYPE html><html>Sign in</html>".encodeToByteArray(), "https://subs.test/en.vtt"))
        assertNull(downloadedSubtitleMimeType("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\">Error</html>".encodeToByteArray(), "https://subs.test/en.ttml"))
        assertNull(downloadedSubtitleMimeType("{\"error\":\"expired\"}".encodeToByteArray(), "https://subs.test/en.vtt"))
        assertNull(downloadedSubtitleMimeType("[{\"error\":\"expired\"}]".encodeToByteArray(), "https://subs.test/en.srt"))
        assertNull(downloadedSubtitleMimeType("<html><tt>Expired</tt></html>".encodeToByteArray(), "https://subs.test/en.ttml"))
        assertEquals(TTML_MIME, downloadedSubtitleMimeType("<?xml version=\"1.0\"?><!-- made by a tool -->\n<tt:tt xmlns:tt=\"http://www.w3.org/ns/ttml\"/>".encodeToByteArray(), "https://subs.test/track"))
        assertEquals(TTML_MIME, downloadedSubtitleMimeType("<?xml version=\"1.0\"?>\n<tt xmlns=\"http://www.w3.org/ns/ttml\"></tt>".encodeToByteArray(), "https://subs.test/track"))
        assertNull(downloadedSubtitleMimeType("plain text".encodeToByteArray(), "https://subs.test/track"))
    }
}
