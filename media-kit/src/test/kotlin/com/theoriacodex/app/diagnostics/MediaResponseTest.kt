@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.diagnostics

import android.app.Application
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MediaResponseTest {
    private fun kind(text: String) = text.toByteArray(Charsets.ISO_8859_1).let { bodyKindOf(it, it.size) }

    private fun kind(vararg bytes: Int) = bytes.map(Int::toByte).toByteArray().let { bodyKindOf(it, it.size) }

    @Test
    fun `the first bytes decide what a response body was (ADR 0265)`() {
        assertEquals(MediaBodyKind.HTML, kind("<!DOCTYPE html><html>"))
        assertEquals(MediaBodyKind.HTML, kind("ï»¿ \n<HTML lang=en>"))
        assertEquals(MediaBodyKind.XML, kind("<?xml version=\"1.0\"?>"))
        assertEquals(MediaBodyKind.JSON, kind("  {\"error\":\"nope\"}"))
        assertEquals(MediaBodyKind.TEXT, kind("Forbidden"))
        assertEquals(MediaBodyKind.GIF, kind("GIF89a"))
        assertEquals(MediaBodyKind.JPEG, kind(0xFF, 0xD8, 0xFF, 0xE0))
        assertEquals(MediaBodyKind.PNG, kind(0x89, 'P'.code, 'N'.code, 'G'.code))
        assertEquals(MediaBodyKind.WEBP, kind("RIFF\u0000\u0000\u0000\u0000WEBPVP8 "))
        assertEquals(MediaBodyKind.ZIP, kind("PK\u0003\u0004"))
        assertEquals(MediaBodyKind.VIDEO, kind("\u0000\u0000\u0000\u0018ftypmp42"))
        assertEquals(MediaBodyKind.VIDEO, kind(0x1A, 0x45, 0xDF, 0xA3, 0x01))
        assertEquals(MediaBodyKind.UNKNOWN, kind(0x00, 0x01, 0x02, 0x03, 0x04))
        assertEquals(MediaBodyKind.EMPTY, bodyKindOf(ByteArray(0), 0))
    }

    @Test
    fun `a content type is kept as its media type only, and only when it looks like one (ADR 0265)`() {
        assertEquals("text/html", mediaTypeOf("Text/HTML; charset=utf-8"))
        assertEquals("video/mp4", mediaTypeOf("video/mp4"))
        assertNull(mediaTypeOf("https://cdn.example/a?token=abc"))
        assertNull(mediaTypeOf("text/" + "a".repeat(80)))
        assertNull(mediaTypeOf(null))
        assertEquals(MediaResponseType.HTML, responseTypeOf("text/html"))
        assertEquals(MediaResponseType.VIDEO, responseTypeOf("application/x-mpegurl"))
        assertEquals(MediaResponseType.OCTET_STREAM, responseTypeOf("binary/octet-stream"))
        assertEquals(MediaResponseType.JSON, responseTypeOf("application/problem+json"))
        assertEquals(MediaResponseType.OTHER, responseTypeOf("application/pdf"))
    }

    @Test
    fun `the sniffer reports once per open from the first bytes, or what arrived when the open ends, and only while a start is under way (ADR 0265)`() {
        val seen = mutableListOf<MediaResponse>()
        val buffer = ByteArray(8)
        val source = SniffingDataSource(ByteArrayDataSource(ByteArray(100) { "<html>"[it % 6].code.toByte() }), { true }) { seen += it }
        source.open(DataSpec(android.net.Uri.EMPTY))
        assertEquals(8, source.read(buffer, 0, 8))
        assertEquals(emptyList<MediaResponse>(), seen)
        repeat(3) { source.read(buffer, 0, 8) }
        assertEquals(listOf(MediaBodyKind.HTML), seen.map { it.body })
        source.read(buffer, 0, 8)
        source.close()
        assertEquals(1, seen.size)

        val short = SniffingDataSource(ByteArrayDataSource("GIF89a".toByteArray()), { true }) { seen += it }
        short.open(DataSpec(android.net.Uri.EMPTY))
        short.read(buffer, 0, 8)
        short.close()
        assertEquals(MediaBodyKind.GIF, seen.last().body)

        val empty = SniffingDataSource(NoBytes(), { true }) { seen += it }
        empty.open(DataSpec(android.net.Uri.EMPTY))
        assertEquals(C.RESULT_END_OF_INPUT, empty.read(buffer, 0, 8))
        assertEquals(MediaBodyKind.EMPTY, seen.last().body)

        val count = seen.size
        val later = SniffingDataSource(ByteArrayDataSource(ByteArray(40)), { true }) { seen += it }
        later.open(DataSpec.Builder().setUri(android.net.Uri.EMPTY).setPosition(4).build())
        later.read(buffer, 0, 8)
        val settled = SniffingDataSource(ByteArrayDataSource(ByteArray(40)), { false }) { seen += it }
        settled.open(DataSpec(android.net.Uri.EMPTY))
        repeat(5) { settled.read(buffer, 0, 8) }
        assertEquals(count, seen.size)
    }

    @Test
    fun `a discarded range prefix and a buffered transfer end cannot signal delivery before the outer read returns bytes (ADR 0274)`() {
        var delivered = 0
        val upstream = object : BaseDataSource(true) {
            override fun open(dataSpec: DataSpec): Long {
                transferStarted(dataSpec)
                return 1L
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                bytesTransferred(4)
                assertEquals(0, delivered)
                buffer[offset] = 5
                bytesTransferred(1)
                transferEnded()
                assertEquals(0, delivered)
                return 1
            }

            override fun getUri(): android.net.Uri? = null
            override fun close() = Unit
        }
        val source = SniffingDataSource(upstream, { true }, { _, _, _ -> { delivered++ } }) {}
        source.open(DataSpec.Builder().setUri(android.net.Uri.EMPTY).setPosition(4).build())
        val buffer = ByteArray(1)
        assertEquals(1, source.read(buffer, 0, 1))
        assertEquals(5, buffer.single().toInt())
        assertEquals(1, delivered)
        source.close()
    }

    private class NoBytes : BaseDataSource(false) {
        override fun open(dataSpec: DataSpec): Long = 0L

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT

        override fun getUri(): android.net.Uri? = null

        override fun close() = Unit
    }
}
