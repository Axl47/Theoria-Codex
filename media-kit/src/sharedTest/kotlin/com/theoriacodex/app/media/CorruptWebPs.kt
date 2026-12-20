package com.theoriacodex.app.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

object CorruptWebPs {
    val whole: ByteArray get() = Base64.getDecoder().decode(TWO_FRAME_WEBP)

    fun truncated(): ByteArray = whole.copyOf(TRUNCATED_BYTES)

    fun headerOnly(): ByteArray = whole.copyOf(HEADER_BYTES).also { header ->
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(RIFF_SIZE_OFFSET, header.size - CHUNK_HEADER)
    }

    fun brokenFramePixels(): ByteArray = whole.also { broken ->
        var chunk = FIRST_CHUNK
        while (chunk + CHUNK_HEADER <= broken.size) {
            val size = ByteBuffer.wrap(broken, chunk + RIFF_SIZE_OFFSET, Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).int
            if (String(broken, chunk, RIFF_SIZE_OFFSET) == "ANMF") {
                val pixels = chunk + CHUNK_HEADER + ANMF_HEADER + CHUNK_HEADER + VP8L_HEADER
                broken.fill(0xFF.toByte(), pixels, chunk + CHUNK_HEADER + size)
            }
            chunk += CHUNK_HEADER + size + (size and 1)
        }
    }

    private const val TRUNCATED_BYTES = 60
    private const val HEADER_BYTES = 30
    private const val RIFF_SIZE_OFFSET = 4
    private const val FIRST_CHUNK = 12
    private const val CHUNK_HEADER = 8
    private const val ANMF_HEADER = 16
    private const val VP8L_HEADER = 5
    private const val TWO_FRAME_WEBP =
        "UklGRoQAAABXRUJQVlA4WAoAAAACAAAAAQAAAQAAQU5JTQYAAAD/////AABBTk1GKAAAAAAAAAAAAAEAAAEAAHgAAAJWUDhMDwAAAC8BQ" +
            "AAABxD9j/4HIqL/AQBBTk1GKAAAAAAAAAAAAAEAAAEAAHgAAABWUDhMDwAAAC8BQAAABxDR//4HIqL/AQA="
}
