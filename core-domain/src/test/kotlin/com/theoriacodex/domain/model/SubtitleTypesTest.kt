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
}
