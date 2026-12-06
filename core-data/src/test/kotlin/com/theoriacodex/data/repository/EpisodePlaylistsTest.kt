package com.theoriacodex.data.repository

import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpisodePlaylistsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `a transport stream playlist is saved as a local VOD list of numbered segments with their durations`() {
        val media = media(segment("a.ts", seconds = 4.0), segment("b.ts", seconds = 4.0), segment("c.ts", seconds = 2.5))

        val layout = hlsLayout(null, media, null)

        assertEquals(
            "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n" +
                "#EXTINF:4.000000,\n1.ts\n#EXTINF:4.000000,\n2.ts\n#EXTINF:2.500000,\n3.ts\n#EXT-X-ENDLIST\n",
            layout.playlists.single(),
        )
        assertEquals(listOf("video/mp2t", "video/mp2t", "video/mp2t"), layout.files.map { it.mime })
    }

    @Test fun `a fragmented playlist marks the discontinuity once and names each distinct init segment, listing a shared one once (ADR 0252)`() {
        val first = HlsInit("$HOST/init-1.mp4", null, null)
        val second = HlsInit("$HOST/init-2.mp4", null, null)
        val media = media(
            segment("a.m4s", init = first),
            segment("b.m4s", init = first),
            segment("c.m4s", init = second, discontinuity = 1),
            segment("d.m4s", init = second, discontinuity = 1),
        )

        val layout = hlsLayout(null, media, null)
        val lines = layout.playlists.single().lines()

        assertEquals(1, lines.count { it == "#EXT-X-DISCONTINUITY" })
        assertEquals(listOf("#EXT-X-MAP:URI=\"1.mp4\"", "#EXT-X-MAP:URI=\"4.mp4\""), lines.filter { it.startsWith("#EXT-X-MAP") })
        assertEquals(listOf("2.m4s", "3.m4s", "5.m4s", "6.m4s"), lines.filter { it.endsWith(".m4s") })
        assertEquals(listOf("video/mp4", "video/iso.segment", "video/iso.segment", "video/mp4", "video/iso.segment", "video/iso.segment"), layout.files.map { it.mime })
        assertTrue(lines.indexOf("#EXT-X-DISCONTINUITY") < lines.indexOf("#EXT-X-MAP:URI=\"4.mp4\""))
    }

    @Test fun `a separate audio rendition becomes a local multivariant list, a video list and an audio list numbered after it`() {
        val video = media(segment("v1.ts"), segment("v2.ts"))
        val audio = media(segment("a1.aac"), segment("a2.aac"))
        val choice = chooseVariant(
            HlsMultivariant(
                variants = listOf(HlsVariant("$HOST/video.m3u8", 2_000_000, "aud", "avc1.64001f,mp4a.40.2", "1920x1080")),
                audio = listOf(HlsRendition("$HOST/audio.m3u8", "aud", "Japanese", true)),
            ),
            dataSaver = false,
        )

        val layout = hlsLayout(choice, video, audio)

        assertEquals(3, layout.playlists.size)
        assertEquals(
            "#EXTM3U\n#EXT-X-VERSION:7\n" +
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"Japanese\",DEFAULT=YES,AUTOSELECT=YES,URI=\"2.m3u8\"\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=2000000,CODECS=\"avc1.64001f,mp4a.40.2\",RESOLUTION=1920x1080,AUDIO=\"audio\"\n1.m3u8\n",
            layout.playlists[0],
        )
        assertEquals(listOf("3.ts", "4.ts"), layout.playlists[1].lines().filter { it.endsWith(".ts") })
        assertEquals(listOf("5.aac", "6.aac"), layout.playlists[2].lines().filter { it.endsWith(".aac") })
        assertEquals(listOf("video/mp2t", "video/mp2t", "audio/aac", "audio/aac"), layout.files.map { it.mime })
    }

    @Test fun `the variant's audio group picks its default rendition that has an address, else the first one`() {
        val variant = HlsVariant("$HOST/v.m3u8", 1_000_000, "aud", null, null)
        val renditions = listOf(
            HlsRendition("$HOST/a1.m3u8", "aud", "First", default = false),
            HlsRendition("$HOST/a2.m3u8", "aud", "Second", default = true),
            HlsRendition("$HOST/other.m3u8", "other", "Other", default = true),
        )

        assertEquals("$HOST/a2.m3u8", chooseVariant(HlsMultivariant(listOf(variant), renditions), dataSaver = false)?.audio?.url)
        assertEquals("$HOST/a1.m3u8", chooseVariant(HlsMultivariant(listOf(variant), renditions.map { it.copy(default = false) }), dataSaver = false)?.audio?.url)
    }

    @Test fun `audio muxed into the video, or a variant with no audio group, has no separate audio`() {
        val muxed = HlsMultivariant(
            listOf(HlsVariant("$HOST/v.m3u8", 1_000_000, "aud", null, null)),
            listOf(HlsRendition(null, "aud", "English", default = true)),
        )
        val ungrouped = HlsMultivariant(
            listOf(HlsVariant("$HOST/v.m3u8", 1_000_000, null, null, null)),
            listOf(HlsRendition("$HOST/a.m3u8", "aud", "English", default = true)),
        )

        assertNull(chooseVariant(muxed, dataSaver = false)?.audio)
        assertNull(chooseVariant(ungrouped, dataSaver = false)?.audio)
        assertEquals(1, hlsLayout(chooseVariant(muxed, dataSaver = false), media(segment("v.ts")), null).playlists.size)
    }

    @Test fun `data saver takes the lowest bandwidth and otherwise the highest`() {
        val playlist = HlsMultivariant(
            listOf(300_000, 900_000, 600_000).map { HlsVariant("$HOST/$it.m3u8", it, null, null, null) },
            emptyList(),
        )

        assertEquals("$HOST/300000.m3u8", chooseVariant(playlist, dataSaver = true)?.video)
        assertEquals("$HOST/900000.m3u8", chooseVariant(playlist, dataSaver = false)?.video)
        assertNull(chooseVariant(HlsMultivariant(emptyList(), emptyList()), dataSaver = false))
    }

    @Test fun `an explicit IV is read with or without its 0x prefix and padded to a full block`() {
        val iv = ByteArray(16) { it.toByte() }
        val hex = iv.joinToString("") { "%02x".format(it) }

        assertArrayEquals(iv, hlsIv("0x$hex", 99))
        assertArrayEquals(iv, hlsIv("0X${hex.uppercase()}", 99))
        assertArrayEquals(iv, hlsIv(hex, 99))
        assertArrayEquals(ByteArray(15) + byteArrayOf(0x0f), hlsIv("0x0f", 99))
        assertArrayEquals(ByteArray(16) { 0xFF.toByte() }, hlsIv("0x" + "ff".repeat(16), 99))
    }

    @Test fun `with no IV the media sequence is the IV, big-endian in 16 bytes`() {
        assertArrayEquals(ByteArray(15) + byteArrayOf(7), hlsIv(null, 7))
        assertArrayEquals(ByteArray(14) + byteArrayOf(0x01, 0x02), hlsIv(null, 0x0102))
        assertArrayEquals(ByteArray(8) + byteArrayOf(0, 0, 0, 1, 0, 0, 0, 0), hlsIv("  ", 1L shl 32))
        assertArrayEquals(ByteArray(16), hlsIv(null, 0))
    }

    @Test fun `decrypting AES-128 gives back what AES-CBC with PKCS5 padding encrypted`() {
        val key = ByteArray(16) { (it * 3).toByte() }
        val iv = hlsIv(null, 12)
        val plain = ByteArray(1_000) { (it % 251).toByte() }
        val encrypted = folder.newFile("segment.encrypted").apply {
            writeBytes(Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(plain))
        }
        val output = File(folder.root, "segment.ts")

        decryptAes128(encrypted, output, key, iv)

        assertArrayEquals(plain, output.readBytes())
    }

    @Test fun `only a finished, unprotected playlist with segments can be downloaded (ADR 0252)`() {
        val segments = listOf(segment("a.ts"))

        assertTrue(HlsMedia(segments, ended = true, protected = false).downloadable())
        assertFalse(HlsMedia(segments, ended = false, protected = false).downloadable())
        assertFalse(HlsMedia(segments, ended = true, protected = true).downloadable())
        assertFalse(HlsMedia(emptyList(), ended = true, protected = false).downloadable())
    }

    private fun media(vararg segments: HlsSegment) = HlsMedia(segments.toList(), ended = true, protected = false)

    private fun segment(name: String, seconds: Double = 4.0, init: HlsInit? = null, discontinuity: Int = 0) =
        HlsSegment("$HOST/$name", null, (seconds * 1_000_000).toLong(), discontinuity, 0, init, null)

    private companion object {
        const val HOST = "https://video.test"
    }
}
