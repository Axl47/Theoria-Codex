package com.theoriacodex.app.media

import android.app.Application
import android.media.MediaCodecInfo
import android.media.MediaFormat
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.theoriacodex.data.repository.MediaFile
import com.theoriacodex.domain.model.SSA_MIME
import com.theoriacodex.domain.model.SUBRIP_MIME
import com.theoriacodex.domain.model.TTML_MIME
import com.theoriacodex.domain.model.VTT_MIME
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class Media3FileProbeTest {
    @get:Rule val folder = TemporaryFolder()

    private val probe = Media3FileProbe()
    private val clip = File("src/androidTest/assets/looping-clip.mp4").readBytes()
    private val fragments = File("src/androidTest/assets/fmp4-fixture")
    private val stream = File("src/sharedTest/assets/stream-fixture")
    private val packedAac = (byteArrayOf(-1, 0xf1.toByte(), 0x50, 0x80.toByte(), 0x08, 0x1f, 0xfc.toByte()) + ByteArray(57)).let { frame -> List(REPEATS) { frame }.reduce(ByteArray::plus) }

    @After fun forgetDecoders() = MediaCodecUtil.clearDecoderInfoCache()

    @Test fun `an MP4 with a 64-bit padding box is recognised with its tracks, and one indexed at its end is read by seeking there (ADR 0290)`() {
        val padding = byteArrayOf(0, 0, 0, 1) + "free".encodeToByteArray() + byteArrayOf(0, 0, 0, 0, 0, 0, 0, 16)

        assertEquals(MediaFile("video/mp4", video = true, audio = true), probe.recognise(file(padding + clip)))
        assertEquals(MediaFile("audio/mp4", video = false, audio = true), probe.recognise(File("src/sharedTest/assets/mp4-fixture/trailing-moov.mov")))
    }

    @Test fun `a web page, JSON, a comment-led page with a tt element, a playlist or a cut-off file is not a media file (ADR 0290)`() {
        val documents = listOf(
            "<!DOCTYPE html><html><body>403 Forbidden</body></html>",
            "  [{\"error\":\"expired\"}]",
            "<!-- x --><html><tt>Expired</tt></html>",
            "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n",
        ).map { file(it.repeat(REPEATS).encodeToByteArray()) }

        documents.forEach { document ->
            assertNull(probe.recognise(document))
            assertNull(probe.segment(document, null))
        }
        assertNull(probe.recognise(file(clip.copyOf(CUT_OFF_BYTES))))
    }

    @Test fun `a fragmented segment is recognised through its init segment, and an error page in its place is not (ADR 0290)`() {
        val init = File(fragments, "init.mp4").readBytes()
        val segment = File(fragments, "s0.m4s")

        assertEquals(MediaFile("video/mp4", video = true, audio = true), probe.segment(segment, init))
        assertNull(probe.segment(segment, null))
        assertNull(probe.segment(file("<html>403</html>".repeat(REPEATS).encodeToByteArray()), init))
        assertNull(probe.segment(file(byteArrayOf(0)), init))
    }

    @Test fun `a transport-stream segment is read as the player's HLS extractors read it, however short and whatever bytes lead it (ADR 0290)`() {
        val video = decrypted(File(stream, "video0.ts"))
        val short = File(stream, "audio2.ts")
        val disguised = file(PNG_SIGNATURE + ByteArray(DISGUISE_BYTES) + video)

        assertEquals(MediaFile("video/mp2t", video = true, audio = false), probe.segment(file(video), null))
        assertEquals(MediaFile("video/mp2t", video = false, audio = true), probe.segment(short, null))
        assertNull(probe.recognise(short))
        assertEquals(MediaFile("video/mp2t", video = true, audio = false), probe.segment(disguised, null))
        assertNull(probe.segment(File(stream, "video0.ts"), null))
    }

    @Test fun `a segment that leaves its tables to the first one of its run is read after it, as the player reads it, and an error page or garbage there is not (ADR 0290)`() {
        val opening = decrypted(File(stream, "video0.ts"))
        val noParameterSets = withoutParameterSets(decrypted(File(stream, "video1.ts")))
        val dependent = file(withoutTables(noParameterSets))
        val page = "<html>403 Forbidden</html>"

        assertEquals(MediaFile("video/mp2t", video = true, audio = false), probe.segment(file(noParameterSets), null))
        assertNull(probe.segment(dependent, null))
        assertEquals(MediaFile("video/mp2t", video = true, audio = false), probe.segment(dependent, opening))
        listOf(page, page.repeat(REPEATS), "[{\"error\":\"expired\"}]").forEach { assertNull(it, probe.segment(file(it.encodeToByteArray()), opening)) }
        assertNull(probe.segment(File(stream, "video1.ts"), opening))
        assertNull(probe.segment(file(opening.copyOf(TABLE_PACKETS * TS_PACKET_BYTES)), opening))
        assertNull(probe.segment(file(page.repeat(REPEATS).encodeToByteArray()), packedAac.copyOf(packedAac.size - 1)))
    }

    @Test fun `a JSON array at a subtitle address and a comment-led error page are dropped, and real WebVTT, SubRip, ASS and TTML are kept (ADR 0290)`() {
        val ttml = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:00:00.000" end="00:00:01.000">Hi</p></div></body></tt>"""

        assertNull(probe.subtitle("[503]".encodeToByteArray(), arrayOf("https://subs.test/en.srt")))
        assertNull(probe.subtitle("[{\"error\":\"expired\"}]".encodeToByteArray(), arrayOf("https://subs.test/en.vtt")))
        assertNull(probe.subtitle("<!-- x --><html><tt>Expired</tt></html>".encodeToByteArray(), arrayOf("https://subs.test/en.ttml")))
        assertNull(probe.subtitle(ByteArray(0), arrayOf("https://subs.test/en.vtt")))
        assertEquals(VTT_MIME, probe.subtitle(File(stream, "subtitles.vtt").readBytes(), arrayOf("https://subs.test/track")))
        assertEquals(SSA_MIME, probe.subtitle(File(stream, "subtitles-ass").readBytes(), arrayOf("https://subs.test/track")))
        assertEquals(SUBRIP_MIME, probe.subtitle("1\n00:00:01,000 --> 00:00:02,000\nHi".toByteArray(Charsets.UTF_16), arrayOf("https://subs.test/track")))
        assertEquals(TTML_MIME, probe.subtitle(ttml.encodeToByteArray(), arrayOf("https://subs.test/track")))
    }

    @Test fun `a video codec the device lists no decoder for is not decodable, while audio, unknown and missing codecs are (ADR 0290)`() {
        ShadowMediaCodecList.addCodec(
            MediaCodecInfoBuilder.newBuilder().setName("c2.test.avc.decoder").setIsEncoder(false)
                .setCapabilities(
                    MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
                        .setMediaFormat(MediaFormat.createVideoFormat(MimeTypes.VIDEO_H264, 1920, 1080))
                        .setColorFormats(intArrayOf(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible))
                        .build(),
                )
                .build(),
        )
        MediaCodecUtil.clearDecoderInfoCache()

        assertTrue(probe.decodable("avc1.64001f,mp4a.40.2"))
        assertTrue(probe.decodable("dvav.09.05"))
        assertTrue(probe.decodable(null))
        assertTrue(probe.decodable("zz99"))
        assertFalse(probe.decodable("hvc1.1.6.L93.B0,mp4a.40.2"))
        assertFalse(probe.decodable("dvh1.05.06"))
    }

    private fun file(bytes: ByteArray) = folder.newFile().apply { writeBytes(bytes) }

    private fun withoutParameterSets(segment: ByteArray): ByteArray = segment.copyOf().also { bytes ->
        for (header in START_CODE.size until bytes.size) {
            if (bytes[header] in PARAMETER_SETS && START_CODE.indices.all { bytes[header - START_CODE.size + it] == START_CODE[it] }) bytes[header] = FILLER
        }
    }

    private fun withoutTables(segment: ByteArray): ByteArray =
        segment.asList().chunked(TS_PACKET_BYTES).filter { it[1].toInt() and 0x1f == VIDEO_PID shr 8 && it[2] == VIDEO_PID.toByte() }.flatten().toByteArray()

    private fun decrypted(file: File): ByteArray {
        val key = File(stream, "key.bin").readBytes()
        return Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(key.size))) }.doFinal(file.readBytes())
    }

    private companion object {
        const val REPEATS = 40
        const val CUT_OFF_BYTES = 2_000
        const val DISGUISE_BYTES = 60
        const val TS_PACKET_BYTES = 188
        const val TABLE_PACKETS = 3
        const val VIDEO_PID = 0x100
        const val FILLER: Byte = 0x0c
        val PARAMETER_SETS = setOf<Byte>(0x67, 0x68)
        val START_CODE = byteArrayOf(0, 0, 1)
        val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    }
}
