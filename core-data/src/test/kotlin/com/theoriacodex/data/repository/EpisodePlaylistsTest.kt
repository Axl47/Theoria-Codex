package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.VideoQuality
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.test.runTest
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

    @Test fun `a fragmented playlist marks the discontinuity once and names each distinct init segment, listing a shared one once (ADR 0255)`() {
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
            VideoQuality.BEST,
            metered = false,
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

    @Test fun `the local multivariant list names subtitle renditions with or without separate audio, and numbers playlists before files (ADR 0298)`() {
        fun subtitles(name: String?, language: String?, vararg segments: String) =
            HlsSubtitles(HlsRendition("$HOST/subs.m3u8", "text", name, default = true, language), media(*segments.map { segment(it) }.toTypedArray()), segments.map { it.encodeToByteArray() })
        val renditions = listOf(subtitles("Full \"CC\"", "en", "en1.webvtt", "en2.webvtt"), subtitles(null, "e\"s", "es.webvtt"), subtitles(" ", null, "x.webvtt"))
        val variant = HlsVariant("$HOST/video.m3u8", 2_000_000, "aud", "avc1.64001f", "1920x1080", subtitleGroup = "text")
        val audio = HlsRendition("$HOST/audio.m3u8", "aud", "Japanese", true)
        val choice = chooseVariant(HlsMultivariant(listOf(variant), listOf(audio), renditions.map { it.rendition } + renditions.first().rendition.copy(group = "other")), VideoQuality.BEST, metered = false)
        assertEquals(renditions.map { it.rendition }, choice?.subtitles)

        val muxed = hlsLayout(choice, media(segment("v1.ts"), segment("v2.ts")), null, renditions)

        val lines = muxed.playlists.first().lines()
        assertEquals(
            listOf(
                "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"Full CC\",LANGUAGE=\"en\",DEFAULT=NO,AUTOSELECT=YES,URI=\"2.m3u8\"",
                "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"es\",LANGUAGE=\"es\",DEFAULT=NO,AUTOSELECT=YES,URI=\"3.m3u8\"",
                "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"Subtitles 3\",DEFAULT=NO,AUTOSELECT=YES,URI=\"4.m3u8\"",
                "#EXT-X-STREAM-INF:BANDWIDTH=2000000,CODECS=\"avc1.64001f\",RESOLUTION=1920x1080,SUBTITLES=\"subs\"",
                "1.m3u8",
            ),
            lines.drop(2).filter { it.isNotEmpty() },
        )
        fun files(playlist: String) = playlist.lines().filterNot { it.startsWith("#") || it.isEmpty() }
        assertEquals(listOf(listOf("5.ts", "6.ts"), listOf("7.vtt", "8.vtt"), listOf("9.vtt"), listOf("10.vtt")), muxed.playlists.drop(1).map(::files))
        assertEquals(listOf("en1.webvtt", "en2.webvtt", "es.webvtt", "x.webvtt"), muxed.subtitles.map { it.decodeToString() })

        val separate = hlsLayout(choice, media(segment("v1.ts")), media(segment("a1.aac")), renditions.take(1))

        assertTrue(separate.playlists.first().contains(",AUDIO=\"audio\",SUBTITLES=\"subs\"\n1.m3u8\n"))
        assertEquals(listOf("URI=\"2.m3u8\"", "URI=\"3.m3u8\""), Regex("URI=\"[^\"]*\"").findAll(separate.playlists.first()).map { it.value }.toList())
        assertEquals(listOf(listOf("4.ts"), listOf("5.aac"), listOf("6.vtt", "7.vtt")), separate.playlists.drop(1).map(::files))
    }

    @Test fun `the variant's audio group uses its default rendition, else the first, and saves it apart only when it has an address (ADR 0255)`() {
        val variant = HlsVariant("$HOST/v.m3u8", 1_000_000, "aud", null, null)
        val renditions = listOf(
            HlsRendition("$HOST/a1.m3u8", "aud", "First", default = false),
            HlsRendition("$HOST/a2.m3u8", "aud", "Second", default = true),
            HlsRendition("$HOST/other.m3u8", "other", "Other", default = true),
        )

        assertEquals("$HOST/a2.m3u8", chooseVariant(HlsMultivariant(listOf(variant), renditions), VideoQuality.BEST, metered = false)?.audio?.url)
        assertEquals("$HOST/a1.m3u8", chooseVariant(HlsMultivariant(listOf(variant), renditions.map { it.copy(default = false) }), VideoQuality.BEST, metered = false)?.audio?.url)
        assertNull(chooseVariant(HlsMultivariant(listOf(variant), listOf(HlsRendition(null, "aud", "Muxed", default = true)) + renditions.map { it.copy(default = false) }), VideoQuality.BEST, metered = false)?.audio)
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

        assertNull(chooseVariant(muxed, VideoQuality.BEST, metered = false)?.audio)
        assertNull(chooseVariant(ungrouped, VideoQuality.BEST, metered = false)?.audio)
        assertEquals(1, hlsLayout(chooseVariant(muxed, VideoQuality.BEST, metered = false), media(segment("v.ts")), null).playlists.size)
    }

    @Test fun `variants follow the app's quality rule by height, skip audio-only ones, and fall back to the lowest bandwidth when none has a height (ADR 0255)`() {
        val sized = HlsMultivariant(
            listOf(
                HlsVariant("$HOST/1080.m3u8", 6_000_000, null, "avc1.640028,mp4a.40.2", "1920x1080"),
                HlsVariant("$HOST/720.m3u8", 3_000_000, null, null, "1280x720"),
                HlsVariant("$HOST/480.m3u8", 1_200_000, null, null, "854x480"),
                HlsVariant("$HOST/audio.m3u8", 100_000, null, "mp4a.40.2", null),
            ),
            emptyList(),
        )
        val unsized = HlsMultivariant(listOf(300_000, 900_000, 600_000).map { HlsVariant("$HOST/$it.m3u8", it, null, null, null) }, emptyList())

        assertEquals("$HOST/1080.m3u8", chooseVariant(sized, VideoQuality.BEST, metered = true)?.video)
        assertEquals("$HOST/1080.m3u8", chooseVariant(sized, VideoQuality.AUTO, metered = false)?.video)
        assertEquals("$HOST/720.m3u8", chooseVariant(sized, VideoQuality.AUTO, metered = true)?.video)
        assertEquals("$HOST/480.m3u8", chooseVariant(sized, VideoQuality.DATA_SAVER, metered = false)?.video)
        assertEquals("$HOST/300000.m3u8", chooseVariant(unsized, VideoQuality.DATA_SAVER, metered = false)?.video)
        assertEquals("$HOST/900000.m3u8", chooseVariant(unsized, VideoQuality.BEST, metered = false)?.video)
        assertNull(chooseVariant(HlsMultivariant(sized.variants.takeLast(1), emptyList()), VideoQuality.BEST, metered = false))
        assertNull(chooseVariant(HlsMultivariant(emptyList(), emptyList()), VideoQuality.BEST, metered = false))
    }

    @Test fun `an explicit IV is read with or without its 0x prefix and padded to a full block, and a malformed one makes the playlist unsavable (ADR 0255)`() {
        val iv = ByteArray(16) { it.toByte() }
        val hex = iv.joinToString("") { "%02x".format(it) }

        assertArrayEquals(iv, hlsIv("0x$hex", 99))
        assertArrayEquals(iv, hlsIv("0X${hex.uppercase()}", 99))
        assertArrayEquals(iv, hlsIv(hex, 99))
        assertArrayEquals(ByteArray(15) + byteArrayOf(0x0f), hlsIv("0x0f", 99))
        assertArrayEquals(ByteArray(16) { 0xFF.toByte() }, hlsIv("0x" + "ff".repeat(16), 99))
        listOf("0x", "0x-1", "0xzz", "0x" + "f".repeat(33)).forEach { bad -> assertTrue(bad, runCatching { hlsIv(bad, 99) }.exceptionOrNull() is NotDownloadable) }
    }

    @Test fun `with no IV the media sequence is the IV, big-endian in 16 bytes`() {
        assertArrayEquals(ByteArray(15) + byteArrayOf(7), hlsIv(null, 7))
        assertArrayEquals(ByteArray(14) + byteArrayOf(0x01, 0x02), hlsIv(null, 0x0102))
        assertArrayEquals(ByteArray(8) + byteArrayOf(0, 0, 0, 1, 0, 0, 0, 0), hlsIv("  ", 1L shl 32))
        assertArrayEquals(ByteArray(16), hlsIv(null, 0))
    }

    @Test fun `decrypting AES-128 gives back what AES-CBC with PKCS5 padding encrypted`() = runTest {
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

    @Test fun `a segment that cannot be decrypted makes its stream unsavable instead of retrying forever (ADR 0255)`() = runTest {
        val unencrypted = folder.newFile("plain.ts").apply { writeBytes(ByteArray(100) { 0x47 }) }

        val failure = runCatching { decryptAes128(unencrypted, File(folder.root, "out.ts"), ByteArray(16), hlsIv(null, 1)) }.exceptionOrNull()

        assertTrue(failure.toString(), failure is NotDownloadable)
    }

    @Test fun `only a finished, unprotected playlist with segments can be downloaded (ADR 0255)`() {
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

    private fun chooseVariant(playlist: HlsMultivariant, quality: VideoQuality, metered: Boolean) = variantsToTry(playlist, quality, metered) { true }.firstOrNull()
}
